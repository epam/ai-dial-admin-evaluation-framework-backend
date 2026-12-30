package com.epam.aidial.evaluation.data.db.repository;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface MetricSetRepository {

    /** Catalogue list: hard-filtered to {@code PUBLIC} sets; PRIVATE sets are reachable only by id. */
    Page<MetricSet> findAll(PageRequest pageRequest, List<FilterCondition> filters, boolean includeTotalCount);

    Optional<MetricSet> findById(UUID id);

    /** Returns the sets with the given ids (any visibility), ascending by id. Unknown ids are absent. */
    List<MetricSet> findAllByIds(Collection<UUID> ids);

    /**
     * Inserts a set. Uses the entity's {@code id} when set (a private set's name is derived from its own id,
     * so the id is generated first), otherwise generates one; {@code version} defaults to 0.
     */
    MetricSet create(MetricSet metricSet);

    /**
     * Updates {@code name} and {@code description} and bumps {@code version}, guarded by the entity's
     * {@code version} (optimistic lock).
     *
     * @throws com.epam.aidial.evaluation.data.db.exception.OptimisticLockException on version mismatch
     */
    MetricSet update(MetricSet metricSet);

    /** Deletes the set; its metric definitions go with it (FK cascade). Fails with an FK violation while attached. */
    boolean deleteById(UUID id);

    boolean existsById(UUID id);

    /** Case-insensitive name check among PUBLIC sets, matching {@code uq_metric_sets_public_name}. */
    boolean existsPublicByNameIgnoreCase(String name);

    /**
     * Updates {@code visibility}, {@code name}, {@code description} and bumps {@code version}, guarded by
     * {@code expectedVersion} (optimistic lock).
     *
     * @throws com.epam.aidial.evaluation.data.db.exception.OptimisticLockException on version mismatch
     */
    void updateVisibilityAndMetadata(
            UUID id,
            MetricSetVisibility visibility,
            String name,
            String description,
            long updatedAt,
            long expectedVersion);

    /**
     * Bumps {@code version} and {@code updated_at_ms} after the set's metric definitions changed. With
     * {@code expectedVersion} (a client's {@code If-Match}) the write is guarded by it; without it the bump is
     * unconditional.
     *
     * @return the new version
     * @throws com.epam.aidial.evaluation.data.db.exception.OptimisticLockException when {@code expectedVersion} does
     *     not match, or the set no longer exists
     */
    long bumpVersion(UUID id, Long expectedVersion);

    // -- suite links --

    /**
     * Links the set to the suite. The {@code tg_test_suite_metric_sets_private_guard} trigger rejects a PRIVATE
     * set already attached elsewhere ({@code PRIVATE_METRIC_SET_ALREADY_ATTACHED}) and a second PRIVATE set on one
     * suite ({@code SUITE_ALREADY_HAS_PRIVATE_METRIC_SET}).
     */
    void attach(UUID testSuiteId, UUID metricSetId);

    /** Removes the link; returns whether a link existed. */
    boolean detach(UUID testSuiteId, UUID metricSetId);

    boolean isAttached(UUID testSuiteId, UUID metricSetId);

    /** All sets attached to the suite (PUBLIC and PRIVATE), ascending by id. */
    List<MetricSet> findAttachedSets(UUID testSuiteId);

    /** Attached set ids (PUBLIC and PRIVATE, ascending) for each given suite in one query; suites without sets map to nothing. */
    Map<UUID, List<UUID>> findAttachedSetIdsBySuiteIds(Collection<UUID> testSuiteIds);

    /** The suite's PRIVATE set, if any (a suite has at most one). */
    Optional<MetricSet> findAttachedPrivateSet(UUID testSuiteId);

    /** Suites the set is attached to, ascending by id. */
    List<MetricSetDependent> findDependents(UUID metricSetId);

    long countDependents(UUID metricSetId);

    /**
     * Names of the suites the set is attached to in which another attached set already has a metric called
     * {@code metricName} (ignoring case), ascending. One indexed query regardless of the number of dependents.
     */
    List<String> findSuiteNamesWithMetricNameInOtherSets(UUID metricSetId, String metricName);
}
