package com.epam.aidial.evaluation.data.db.repository;

import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.METRIC_SETS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITES;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITE_METRIC_DEFINITIONS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITE_METRIC_SETS;

import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.jooq.meta.tables.TestSuiteMetricSets;
import com.epam.aidial.evaluation.data.db.jooq.meta.tables.records.MetricSetsRecord;
import com.epam.aidial.evaluation.data.db.mapper.MetricSetRecordMapper;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import com.epam.aidial.evaluation.data.db.repository.sql.FilterWhitelists;
import com.epam.aidial.evaluation.data.db.repository.sql.OrderByBuilder;
import com.epam.aidial.evaluation.data.db.repository.sql.PageRequestSqlBuilder;
import com.epam.aidial.evaluation.data.db.repository.sql.SortWhitelists;
import com.epam.aidial.evaluation.data.db.repository.sql.WhereBuilder;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.SortField;
import org.jooq.impl.DSL;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Slf4j
@Repository
@LogExecution
@RequiredArgsConstructor
@ConditionalOnProperty(name = "datasource.meta.vendor", havingValue = "POSTGRES")
public class PostgresMetricSetRepository implements MetricSetRepository {

    @Qualifier("metaDsl")
    private final DSLContext dsl;

    private final MetricSetRecordMapper recordMapper;
    private final TransactionTimestampContext transactionTimestampContext;
    private final WhereBuilder whereBuilder;
    private final OrderByBuilder orderByBuilder;

    @Override
    public Page<MetricSet> findAll(PageRequest pageRequest, List<FilterCondition> filters, boolean includeTotalCount) {
        if (pageRequest == null) {
            throw new IllegalArgumentException("pageRequest must not be null");
        }

        // Visibility is not in FilterWhitelists.METRIC_SETS, so user filters cannot override this predicate.
        final Condition condition = whereBuilder
                .build(filters, FilterWhitelists.METRIC_SETS)
                .and(METRIC_SETS.VISIBILITY.eq(MetricSetVisibility.PUBLIC.getValue()));
        final long totalCount = includeTotalCount ? count(condition) : -1;
        final List<SortField<?>> orderBy = orderByBuilder.build(pageRequest.getSort(), SortWhitelists.METRIC_SETS);

        final List<MetricSet> content = dsl.selectFrom(METRIC_SETS)
                .where(condition)
                .orderBy(orderBy)
                .limit(PageRequestSqlBuilder.limit(pageRequest))
                .offset(PageRequestSqlBuilder.offset(pageRequest))
                .fetch(recordMapper::map);

        return includeTotalCount ? Page.of(content, pageRequest, totalCount) : Page.withoutTotal(content, pageRequest);
    }

    @Override
    public Optional<MetricSet> findById(UUID id) {
        return dsl.selectFrom(METRIC_SETS)
                .where(METRIC_SETS.ID.eq(id.toString()))
                .fetchOptional(recordMapper::map);
    }

    @Override
    public List<MetricSet> findAllByIds(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return dsl.selectFrom(METRIC_SETS)
                .where(METRIC_SETS.ID.in(toStrings(ids)))
                .orderBy(METRIC_SETS.ID.asc())
                .fetch(recordMapper::map);
    }

    @Override
    public MetricSet create(MetricSet metricSet) {
        if (metricSet.getVisibility() == null) {
            throw new IllegalArgumentException("Metric set visibility is required");
        }
        final long now = transactionTimestampContext.getTimestamp();
        if (metricSet.getId() == null) {
            metricSet.setId(UUID.randomUUID());
        }
        if (metricSet.getVersion() == null) {
            metricSet.setVersion(0L);
        }
        metricSet.setCreatedAt(now);
        metricSet.setUpdatedAt(now);

        dsl.insertInto(METRIC_SETS)
                .set(METRIC_SETS.ID, metricSet.getId().toString())
                .set(METRIC_SETS.NAME, metricSet.getName())
                .set(METRIC_SETS.DESCRIPTION, metricSet.getDescription())
                .set(METRIC_SETS.VISIBILITY, metricSet.getVisibility().getValue())
                .set(METRIC_SETS.VERSION, metricSet.getVersion())
                .set(METRIC_SETS.CREATED_BY, metricSet.getCreatedBy())
                .set(METRIC_SETS.CREATED_AT_MS, now)
                .set(METRIC_SETS.UPDATED_AT_MS, now)
                .execute();
        log.debug("Created MetricSet with id: {}", metricSet.getId());
        return metricSet;
    }

    @Override
    public MetricSet update(MetricSet metricSet) {
        final Long version = metricSet.getVersion();
        if (version == null) {
            throw new IllegalArgumentException("Version is required for update (optimistic locking)");
        }
        final long now = transactionTimestampContext.getTimestamp();

        final MetricSetsRecord updated = dsl.update(METRIC_SETS)
                .set(METRIC_SETS.NAME, metricSet.getName())
                .set(METRIC_SETS.DESCRIPTION, metricSet.getDescription())
                .set(METRIC_SETS.VERSION, METRIC_SETS.VERSION.add(1))
                .set(METRIC_SETS.UPDATED_AT_MS, now)
                .where(METRIC_SETS.ID.eq(metricSet.getId().toString()).and(METRIC_SETS.VERSION.eq(version)))
                .returning()
                .fetchOne();

        if (updated == null) {
            throw new OptimisticLockException(
                    "Metric set version conflict: expected version " + version + " for id " + metricSet.getId());
        }
        log.debug("Updated MetricSet with id: {}", metricSet.getId());
        return recordMapper.map(updated);
    }

    @Override
    public boolean deleteById(UUID id) {
        // FK test_suite_metric_sets.metric_set_id is ON DELETE RESTRICT: an attached set cannot be deleted.
        final int deleted = dsl.deleteFrom(METRIC_SETS)
                .where(METRIC_SETS.ID.eq(id.toString()))
                .execute();
        log.debug("Deleted MetricSet with id: {}, rows affected: {}", id, deleted);
        return deleted > 0;
    }

    @Override
    public boolean existsById(UUID id) {
        return dsl.fetchExists(METRIC_SETS, METRIC_SETS.ID.eq(id.toString()));
    }

    @Override
    public boolean existsPublicByNameIgnoreCase(String name) {
        return dsl.fetchExists(
                METRIC_SETS,
                DSL.lower(METRIC_SETS.NAME)
                        .eq(name.toLowerCase(Locale.ROOT))
                        .and(METRIC_SETS.VISIBILITY.eq(MetricSetVisibility.PUBLIC.getValue())));
    }

    @Override
    public void updateVisibilityAndMetadata(
            UUID id,
            MetricSetVisibility visibility,
            String name,
            String description,
            long updatedAt,
            long expectedVersion) {
        final int updated = dsl.update(METRIC_SETS)
                .set(METRIC_SETS.VISIBILITY, visibility.getValue())
                .set(METRIC_SETS.NAME, name)
                .set(METRIC_SETS.DESCRIPTION, description)
                .set(METRIC_SETS.VERSION, METRIC_SETS.VERSION.add(1))
                .set(METRIC_SETS.UPDATED_AT_MS, updatedAt)
                .where(METRIC_SETS.ID.eq(id.toString()).and(METRIC_SETS.VERSION.eq(expectedVersion)))
                .execute();
        if (updated == 0) {
            throw new OptimisticLockException(
                    "Metric set version conflict: expected version " + expectedVersion + " for id " + id);
        }
    }

    @Override
    public long bumpVersion(UUID id, Long expectedVersion) {
        Condition condition = METRIC_SETS.ID.eq(id.toString());
        if (expectedVersion != null) {
            condition = condition.and(METRIC_SETS.VERSION.eq(expectedVersion));
        }
        return dsl.update(METRIC_SETS)
                .set(METRIC_SETS.VERSION, METRIC_SETS.VERSION.add(1))
                .set(METRIC_SETS.UPDATED_AT_MS, transactionTimestampContext.getTimestamp())
                .where(condition)
                .returning(METRIC_SETS.VERSION)
                .fetchOptional(METRIC_SETS.VERSION)
                .orElseThrow(() -> new OptimisticLockException(
                        "Metric set version conflict: expected version " + expectedVersion + " for id " + id));
    }

    @Override
    public void attach(UUID testSuiteId, UUID metricSetId) {
        dsl.insertInto(TEST_SUITE_METRIC_SETS)
                .set(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID, testSuiteId.toString())
                .set(TEST_SUITE_METRIC_SETS.METRIC_SET_ID, metricSetId.toString())
                .set(TEST_SUITE_METRIC_SETS.ATTACHED_AT, transactionTimestampContext.getTimestamp())
                .execute();
        log.debug("Attached MetricSet {} to test suite {}", metricSetId, testSuiteId);
    }

    @Override
    public boolean detach(UUID testSuiteId, UUID metricSetId) {
        final int deleted = dsl.deleteFrom(TEST_SUITE_METRIC_SETS)
                .where(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID.eq(testSuiteId.toString()))
                .and(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.eq(metricSetId.toString()))
                .execute();
        log.debug("Detached MetricSet {} from test suite {}, rows affected: {}", metricSetId, testSuiteId, deleted);
        return deleted > 0;
    }

    @Override
    public boolean isAttached(UUID testSuiteId, UUID metricSetId) {
        return dsl.fetchExists(
                TEST_SUITE_METRIC_SETS,
                TEST_SUITE_METRIC_SETS
                        .TEST_SUITE_ID
                        .eq(testSuiteId.toString())
                        .and(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.eq(metricSetId.toString())));
    }

    @Override
    public List<MetricSet> findAttachedSets(UUID testSuiteId) {
        return dsl.select(METRIC_SETS.fields())
                .from(METRIC_SETS)
                .join(TEST_SUITE_METRIC_SETS)
                .on(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.eq(METRIC_SETS.ID))
                .where(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID.eq(testSuiteId.toString()))
                .orderBy(METRIC_SETS.ID.asc())
                .fetchInto(METRIC_SETS)
                .map(recordMapper::map);
    }

    @Override
    public Map<UUID, List<UUID>> findAttachedSetIdsBySuiteIds(Collection<UUID> testSuiteIds) {
        if (testSuiteIds.isEmpty()) {
            return Map.of();
        }
        final Map<UUID, List<UUID>> grouped = new HashMap<>();
        dsl.select(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID, TEST_SUITE_METRIC_SETS.METRIC_SET_ID)
                .from(TEST_SUITE_METRIC_SETS)
                .where(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID.in(toStrings(testSuiteIds)))
                .orderBy(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.asc())
                .forEach(r -> grouped.computeIfAbsent(UUID.fromString(r.value1()), k -> new ArrayList<>())
                        .add(UUID.fromString(r.value2())));
        return grouped;
    }

    @Override
    public Optional<MetricSet> findAttachedPrivateSet(UUID testSuiteId) {
        return dsl.select(METRIC_SETS.fields())
                .from(METRIC_SETS)
                .join(TEST_SUITE_METRIC_SETS)
                .on(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.eq(METRIC_SETS.ID))
                .where(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID.eq(testSuiteId.toString()))
                .and(METRIC_SETS.VISIBILITY.eq(MetricSetVisibility.PRIVATE.getValue()))
                .fetchOptionalInto(METRIC_SETS)
                .map(recordMapper::map);
    }

    @Override
    public List<MetricSetDependent> findDependents(UUID metricSetId) {
        return dsl.select(TEST_SUITES.ID, TEST_SUITES.NAME, TEST_SUITES.DESCRIPTION)
                .from(TEST_SUITES)
                .join(TEST_SUITE_METRIC_SETS)
                .on(TEST_SUITE_METRIC_SETS.TEST_SUITE_ID.eq(TEST_SUITES.ID))
                .where(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.eq(metricSetId.toString()))
                .orderBy(TEST_SUITES.ID.asc())
                .fetch(r -> MetricSetDependent.builder()
                        .id(UUID.fromString(r.get(TEST_SUITES.ID)))
                        .name(r.get(TEST_SUITES.NAME))
                        .description(r.get(TEST_SUITES.DESCRIPTION))
                        .build());
    }

    @Override
    public long countDependents(UUID metricSetId) {
        final Long count = dsl.selectCount()
                .from(TEST_SUITE_METRIC_SETS)
                .where(TEST_SUITE_METRIC_SETS.METRIC_SET_ID.eq(metricSetId.toString()))
                .fetchOne(0, Long.class);
        return count != null ? count : 0L;
    }

    @Override
    public List<String> findSuiteNamesWithMetricNameInOtherSets(UUID metricSetId, String metricName) {
        final TestSuiteMetricSets ownLink = TEST_SUITE_METRIC_SETS.as("own_link");
        final TestSuiteMetricSets siblingLink = TEST_SUITE_METRIC_SETS.as("sibling_link");
        // own_link: suites this set is attached to; sibling_link: the other sets of those suites; the metric lookup
        // matches uq_tsmd_set_name (metric_set_id, LOWER(name)).
        return dsl.selectDistinct(TEST_SUITES.NAME)
                .from(ownLink)
                .join(siblingLink)
                .on(siblingLink.TEST_SUITE_ID.eq(ownLink.TEST_SUITE_ID))
                .and(siblingLink.METRIC_SET_ID.ne(ownLink.METRIC_SET_ID))
                .join(TEST_SUITE_METRIC_DEFINITIONS)
                .on(TEST_SUITE_METRIC_DEFINITIONS.METRIC_SET_ID.eq(siblingLink.METRIC_SET_ID))
                .and(DSL.lower(TEST_SUITE_METRIC_DEFINITIONS.NAME).eq(DSL.lower(DSL.val(metricName))))
                .join(TEST_SUITES)
                .on(TEST_SUITES.ID.eq(ownLink.TEST_SUITE_ID))
                .where(ownLink.METRIC_SET_ID.eq(metricSetId.toString()))
                .orderBy(TEST_SUITES.NAME.asc())
                .fetch(TEST_SUITES.NAME);
    }

    private long count(Condition condition) {
        final Long count = dsl.selectCount().from(METRIC_SETS).where(condition).fetchOne(0, Long.class);
        return count != null ? count : 0L;
    }

    private static List<String> toStrings(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).toList();
    }
}
