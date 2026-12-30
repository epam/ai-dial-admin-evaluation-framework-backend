package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.configuration.properties.validation.RevalidationProperties;
import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetCloneRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.InvalidOperationException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationDetector;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.mapper.MetricSetMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Copies Metric Sets: a standalone PUBLIC copy, a copy merged into a suite's private set ("create or merge into the
 * suite's private set", also used by detach), and the set handling of a suite clone. Copies get fresh metric ids and
 * keep the source's stored validity; the source is never modified.
 *
 * <p>A suite's private set is found or created through {@link MetricSetService#findOrCreatePrivateSet}, which
 * serializes creation on the suite row. Metrics that reference EF-managed files are not copied anywhere their
 * owner's lifecycle does not cover ({@link MetricSetFileRefGuard}): a copy into a suite may keep only that suite's
 * own files. Depends only on repositories,
 * {@link MetricSetService} and the suite provider, never on {@code TestSuiteService}.
 */
@Slf4j
@Service
@LogExecution
@RequiredArgsConstructor
public class MetricSetCloneService {

    private static final String CLONE_SUFFIX_BASE = " (clone)";

    private final MetricSetRepository metricSetRepository;
    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;
    private final MetricSetService metricSetService;
    private final MetricSetSuiteProvider suiteProvider;
    private final MetricNameCollisionChecker collisionChecker;
    private final MetricSetFileRefGuard fileRefGuard;
    private final MetricSetMapper metricSetMapper;
    private final AuthorResolver authorResolver;
    private final RevalidationProperties revalidationProperties;
    private final TransactionTimestampContext transactionTimestampContext;

    /**
     * The sets a suite clone will be attached to: PUBLIC sets by reference, plus the source's PRIVATE set to be
     * copied ({@code null} when the source has none).
     */
    public record SuiteCloneSets(List<UUID> publicSetIds, UUID privateSourceSetId) {}

    /**
     * Clones a set. Without {@code bindToSuiteId} the result is a new PUBLIC set (name derived as
     * {@code "<source> (clone)"} unless given). With it, the metrics are copied into that suite's private set
     * (created when missing, which bumps the suite's {@code version}) and that set is returned; a name collision
     * with the suite's other sets is a 409.
     *
     * @throws MetricSetRuleException {@code FILE_REFERENCE_IN_SHARED_METRIC_SET} when a source metric
     *     references files of a test suite other than the target (any suite, for a PUBLIC copy)
     */
    @Transactional("metaTransactionManager")
    public MetricSetResponseDto cloneSet(UUID sourceId, MetricSetCloneRequestDto dto, Jwt jwt) {
        log.info("Cloning Metric Set {}", sourceId);
        if (dto.getBindToSuiteId() != null) {
            metricSetRepository.findById(sourceId).orElseThrow(() -> notFound(sourceId));
            return mergeIntoSuitePrivateSet(sourceId, dto.getBindToSuiteId(), jwt);
        }
        final MetricSet source = metricSetRepository.findById(sourceId).orElseThrow(() -> notFound(sourceId));
        return copyAsPublicSet(source, dto, jwt);
    }

    /**
     * Turns an attached PUBLIC set into the suite's own copy: its metrics go into the suite's private set
     * (created when the suite has none) and the PUBLIC set is unattached; the PUBLIC set itself is untouched. The
     * suite's {@code version} is bumped (its attachments changed).
     *
     * @throws InvalidOperationException the set is PRIVATE or not attached to the suite (HTTP 409)
     * @throws MetricSetRuleException {@code METRIC_NAME_COLLISION}, or {@code FILE_REFERENCE_IN_SHARED_METRIC_SET}
     *     when a metric references another suite's or any dataset's files
     */
    @Transactional("metaTransactionManager")
    public void detach(UUID suiteId, UUID setId, Jwt jwt) {
        log.info("Detaching Metric Set {} from test suite {} as the suite's own copy", setId, suiteId);
        suiteProvider.getSuite(suiteId);
        final MetricSet set = metricSetRepository.findById(setId).orElseThrow(() -> notFound(setId));

        if (set.getVisibility() == MetricSetVisibility.PRIVATE) {
            throw new InvalidOperationException("Metric set " + setId + " is PRIVATE and cannot be detached as a copy");
        }
        if (!metricSetRepository.isAttached(suiteId, setId)) {
            throw new InvalidOperationException("Metric set " + setId + " is not attached to test suite " + suiteId);
        }

        final Set<String> names = metricDefinitionRepository.findNamesByMetricSetIds(Set.of(setId));
        collisionChecker.assertNamesFreeInSuite(suiteId, names, Set.of(setId));
        fileRefGuard.assertSetCopyableInto(setId, suiteId);
        final MetricSet target = metricSetService.findOrCreatePrivateSet(suiteId, jwt);
        copyMetrics(setId, target.getId(), null, null);
        metricSetRepository.detach(suiteId, setId);
        metricSetRepository.bumpVersion(target.getId(), null);
        suiteProvider.refreshScoreWarnings(suiteId);
        suiteProvider.bumpVersion(suiteId, null);
    }

    /**
     * Resolves which sets a clone of the suite gets: the source's PRIVATE set is always copied; its PUBLIC sets are
     * shared by reference, or replaced by exactly the listed PUBLIC sets when {@code overrideIds} is given.
     *
     * @throws ValidationException duplicate ids, or more than the PUBLIC cap
     * @throws EntityNotFoundException an unknown set id
     * @throws MetricSetRuleException {@code PRIVATE_METRIC_SET_ALREADY_ATTACHED} for a listed PRIVATE set
     */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public SuiteCloneSets planSuiteClone(UUID sourceSuiteId, List<UUID> overrideIds) {
        final List<MetricSet> attached = metricSetRepository.findAttachedSets(sourceSuiteId);
        // As with datasets, a private set is never replaced by an override: it is always copied with the suite.
        final UUID privateId = attached.stream()
                .filter(set -> set.getVisibility() == MetricSetVisibility.PRIVATE)
                .map(MetricSet::getId)
                .findFirst()
                .orElse(null);
        if (overrideIds == null) {
            final List<UUID> publicIds = attached.stream()
                    .filter(set -> set.getVisibility() == MetricSetVisibility.PUBLIC)
                    .map(MetricSet::getId)
                    .toList();
            return new SuiteCloneSets(publicIds, privateId);
        }
        final Set<UUID> requested = new LinkedHashSet<>(overrideIds);
        if (requested.size() != overrideIds.size()) {
            throw new ValidationException("metricSetIds must not contain duplicates");
        }
        if (requested.size() > ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS) {
            throw new ValidationException("A test suite can have at most "
                    + ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS + " PUBLIC metric sets attached (requested "
                    + requested.size() + ")");
        }
        final Map<UUID, MetricSet> found = metricSetRepository.findAllByIds(requested).stream()
                .collect(Collectors.toMap(MetricSet::getId, Function.identity()));
        for (UUID id : requested) {
            final MetricSet set = found.get(id);
            if (set == null) {
                throw notFound(id);
            }
            if (set.getVisibility() == MetricSetVisibility.PRIVATE) {
                throw new MetricSetRuleException(
                        MetricSetErrorCode.PRIVATE_METRIC_SET_ALREADY_ATTACHED,
                        MetricSetRuleException.PRIVATE_METRIC_SET_ALREADY_ATTACHED_MESSAGE);
            }
        }
        return new SuiteCloneSets(List.copyOf(requested), privateId);
    }

    /** Metric names the clone will have, for the clone's score-reference validation before any write. */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public Set<String> namesOf(SuiteCloneSets plan) {
        final Set<UUID> ids = new HashSet<>(plan.publicSetIds());
        if (plan.privateSourceSetId() != null) {
            ids.add(plan.privateSourceSetId());
        }
        return metricDefinitionRepository.findNamesByMetricSetIds(ids);
    }

    /**
     * Attaches the planned PUBLIC sets to the new suite and copies the source's private set into a new private
     * set (file references rewritten from {@code sourcePrefix} to {@code targetPrefix}). Joins the caller's
     * transaction; the new suite row must already exist.
     *
     * @return ids of every set now attached to the new suite, ascending
     * @throws MetricSetRuleException {@code METRIC_NAME_COLLISION} across the resulting sets
     */
    @Transactional("metaTransactionManager")
    public List<UUID> applySuiteClone(
            SuiteCloneSets plan, UUID newSuiteId, String sourcePrefix, String targetPrefix, String createdBy) {
        final Set<UUID> attached = new TreeSet<>();
        if (!plan.publicSetIds().isEmpty()) {
            final List<MetricSet> existing = metricSetRepository.findAllByIds(plan.publicSetIds());
            if (existing.size() != plan.publicSetIds().size()) {
                final Set<UUID> present =
                        existing.stream().map(MetricSet::getId).collect(Collectors.toSet());
                plan.publicSetIds().stream()
                        .filter(id -> !present.contains(id))
                        .findFirst()
                        .ifPresent(missing -> {
                            throw notFound(missing);
                        });
            }
            plan.publicSetIds().forEach(id -> {
                metricSetRepository.attach(newSuiteId, id);
                attached.add(id);
            });
        }
        if (plan.privateSourceSetId() != null) {
            final MetricSet copy = metricSetService.createPrivateSetFor(newSuiteId, createdBy);
            copyMetrics(plan.privateSourceSetId(), copy.getId(), sourcePrefix, targetPrefix);
            attached.add(copy.getId());
        }
        if (attached.size() > 1) {
            collisionChecker.assertNoCollisionAcross(newSuiteId, attached);
        }
        return List.copyOf(attached);
    }

    private MetricSetResponseDto copyAsPublicSet(MetricSet source, MetricSetCloneRequestDto dto, Jwt jwt) {
        fileRefGuard.assertSetShareable(source.getId());
        final String name = StringUtils.isNotBlank(dto.getName()) ? dto.getName() : deriveCloneName(source.getName());
        final String description = dto.getDescription() != null ? dto.getDescription() : source.getDescription();
        final MetricSet created;
        try {
            created = metricSetRepository.create(MetricSet.builder()
                    .id(UUID.randomUUID())
                    .name(name)
                    .description(description)
                    .visibility(MetricSetVisibility.PUBLIC)
                    .createdBy(authorResolver.getCreatedBy(jwt))
                    .build());
        } catch (DataIntegrityViolationException ex) {
            UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                    ex, "A metric set with name '" + name + "' already exists", name);
            throw ex;
        }
        copyMetrics(source.getId(), created.getId(), null, null);
        return metricSetMapper.toDto(created);
    }

    private MetricSetResponseDto mergeIntoSuitePrivateSet(UUID sourceId, UUID suiteId, Jwt jwt) {
        suiteProvider.getSuite(suiteId);
        metricSetRepository.findById(sourceId).orElseThrow(() -> notFound(sourceId));

        final Set<String> names = metricDefinitionRepository.findNamesByMetricSetIds(Set.of(sourceId));
        collisionChecker.assertNamesFreeInSuite(suiteId, names, Set.of());
        fileRefGuard.assertSetCopyableInto(sourceId, suiteId);
        final boolean hadPrivateSet =
                metricSetRepository.findAttachedPrivateSet(suiteId).isPresent();
        final MetricSet target = metricSetService.findOrCreatePrivateSet(suiteId, jwt);
        copyMetrics(sourceId, target.getId(), null, null);
        metricSetRepository.bumpVersion(target.getId(), null);
        suiteProvider.refreshScoreWarnings(suiteId);
        if (!hadPrivateSet) {
            suiteProvider.bumpVersion(suiteId, null);
        }
        return metricSetMapper.toDto(
                metricSetRepository.findById(target.getId()).orElseThrow(() -> notFound(target.getId())));
    }

    /**
     * Copies every metric of {@code sourceSetId} into {@code targetSetId} with fresh ids, in batches. Stored
     * validity is copied verbatim; when both prefixes are given, suite file references are rewritten.
     */
    private void copyMetrics(UUID sourceSetId, UUID targetSetId, String sourcePrefix, String targetPrefix) {
        final int batchSize = revalidationProperties.getBatchSize();
        final long timestamp = transactionTimestampContext.getTimestamp();
        int offset = 0;
        while (true) {
            final List<TestSuiteMetricDefinition> batch =
                    metricDefinitionRepository.findBatchByMetricSetId(sourceSetId, offset, batchSize);
            if (batch.isEmpty()) {
                return;
            }
            final List<TestSuiteMetricDefinition> copies = new ArrayList<>(batch.size());
            for (TestSuiteMetricDefinition tsmd : batch) {
                copies.add(TestSuiteMetricDefinition.builder()
                        .id(UUID.randomUUID())
                        .metricSetId(targetSetId)
                        .metricDeclarationId(tsmd.getMetricDeclarationId())
                        .metricDeclarationVersionId(tsmd.getMetricDeclarationVersionId())
                        .name(tsmd.getName())
                        .configBindings(rewriteRef(tsmd.getConfigBindings(), sourcePrefix, targetPrefix))
                        .inputBindings(rewriteRef(tsmd.getInputBindings(), sourcePrefix, targetPrefix))
                        .condition(tsmd.getCondition())
                        .enabled(tsmd.isEnabled())
                        .valid(tsmd.isValid())
                        .validationWarnings(tsmd.getValidationWarnings())
                        .build());
            }
            metricDefinitionRepository.batchInsert(copies, timestamp);
            offset += batch.size();
        }
    }

    /** {@code "<name> (clone)"}, then {@code "(clone 2)"}, … until no PUBLIC set has that name (ignoring case). */
    private String deriveCloneName(String sourceName) {
        for (int counter = 1; ; counter++) {
            final String candidate = buildCandidate(sourceName, counter);
            if (!metricSetRepository.existsPublicByNameIgnoreCase(candidate)) {
                return candidate;
            }
        }
    }

    private static String buildCandidate(String sourceName, int counter) {
        final String suffix = counter == 1 ? CLONE_SUFFIX_BASE : " (clone " + counter + ")";
        final int maxBase = ValidationConstants.MAX_METRIC_SET_NAME_LENGTH - suffix.length();
        final String base = sourceName.length() > maxBase ? sourceName.substring(0, maxBase) : sourceName;
        return base + suffix;
    }

    private static String rewriteRef(String value, String sourcePrefix, String targetPrefix) {
        if (value == null || sourcePrefix == null || targetPrefix == null) {
            return value;
        }
        return value.replace(sourcePrefix, targetPrefix);
    }

    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Metric set not found with id: " + id);
    }
}
