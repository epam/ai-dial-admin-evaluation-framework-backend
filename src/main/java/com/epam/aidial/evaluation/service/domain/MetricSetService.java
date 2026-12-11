package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.data.db.exception.InvalidFilterException;
import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetDependentSuiteDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetPublishRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.page.PageResponseMapper;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.FilterValidationException;
import com.epam.aidial.evaluation.service.domain.exception.InvalidOperationException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationDetector;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.MetricSetMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
 * Lifecycle of the Metric Set entity itself: CRUD, visibility transition and publish. The metric definitions inside
 * a set are handled by {@link MetricSetMetricDefinitionService}; attaching sets to suites by the suite service.
 *
 * <p>Lock order everywhere: set row first, then suite rows. A suite is only reached through
 * {@link MetricSetSuiteProvider}, never through {@code TestSuiteService}.
 */
@Slf4j
@Service
@LogExecution
@RequiredArgsConstructor
public class MetricSetService {

    private static final String PRIVATE_SET_NAME_PREFIX = "METRIC_SET_";

    private final MetricSetRepository metricSetRepository;
    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;
    private final MetricSetSuiteProvider suiteProvider;
    private final MetricSetDependents dependents;
    private final MetricNameCollisionChecker collisionChecker;
    private final MetricSetMapper metricSetMapper;
    private final AuthorResolver authorResolver;
    private final SortParser sortParser;
    private final FilterParser filterParser;
    private final TransactionTimestampContext transactionTimestampContext;

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public PageResponseDto<MetricSetResponseDto> getAll(
            int page, int size, List<String> sort, List<String> filter, boolean includeTotalCount) {
        final PageRequest pageRequest = PageRequest.builder()
                .page(page)
                .size(size)
                .sort(sortParser.parse(sort != null ? sort : List.of()))
                .build();
        final List<FilterCondition> filters = filterParser.parse(filter != null ? filter : List.of());
        try {
            final Page<MetricSet> result = metricSetRepository.findAll(pageRequest, filters, includeTotalCount);
            return PageResponseMapper.from(result, metricSetMapper::toDto, includeTotalCount);
        } catch (InvalidFilterException ex) {
            throw new FilterValidationException(ex.getMessage(), ex.getDetails());
        }
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public MetricSetResponseDto getById(UUID id) {
        return metricSetMapper.toDto(requireSet(id));
    }

    /** Suites the set is attached to; 404 when the set does not exist. */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<MetricSetDependentSuiteDto> getDependentSuites(UUID id) {
        requireSet(id);
        return metricSetRepository.findDependents(id).stream()
                .map(metricSetMapper::toDependentDto)
                .toList();
    }

    /**
     * Creates a PUBLIC set, or a PRIVATE set that is attached to {@code bindToSuiteId} in the same transaction.
     * The attach is pre-checked against the one-private-set-per-suite rule; the DB trigger closes the race.
     */
    @Transactional("metaTransactionManager")
    public MetricSetResponseDto create(MetricSetRequestDto dto, Jwt jwt) {
        log.info("Creating Metric Set '{}' ({})", dto.getName(), dto.getVisibility());
        validateVisibilityBinding(dto);
        final boolean isPrivate = dto.getVisibility() == MetricSetVisibility.PRIVATE;
        if (isPrivate) {
            suiteProvider.getSuite(dto.getBindToSuiteId());
            assertSuiteHasNoPrivateSet(dto.getBindToSuiteId(), null);
        }

        final MetricSet entity = metricSetMapper.toEntity(dto, authorResolver.getCreatedBy(jwt));
        try {
            final MetricSet saved = metricSetRepository.create(entity);
            if (isPrivate) {
                metricSetRepository.attach(dto.getBindToSuiteId(), saved.getId());
            }
            return metricSetMapper.toDto(saved);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, entity.getName());
            throw ex;
        }
    }

    /**
     * Updates name and description under the set's row lock and the {@code If-Match} version. Metric content
     * is edited through the metric-definition endpoints, so no suite needs revalidation here.
     */
    @Transactional("metaTransactionManager")
    public MetricSetResponseDto update(UUID id, MetricSetRequestDto dto, Long expectedVersion) {
        log.info("Updating Metric Set {}", id);
        final MetricSet existing = metricSetRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
        if (expectedVersion != null && !expectedVersion.equals(existing.getVersion())) {
            throw new VersionConflictException(
                    "Metric set version conflict: expected " + expectedVersion + " but current is "
                            + existing.getVersion(),
                    id,
                    expectedVersion);
        }

        metricSetMapper.update(existing, dto);
        final MetricSet updated;
        try {
            updated = metricSetRepository.update(existing);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, existing.getName());
            throw ex;
        } catch (OptimisticLockException ex) {
            throw new VersionConflictException(ex.getMessage(), id, expectedVersion);
        }
        dependents.refreshScoreWarnings(id);
        return metricSetMapper.toDto(updated);
    }

    /**
     * Deletes a set. A PUBLIC set with dependents is rejected (409 {@code INVALID_OPERATION}); a PRIVATE set is
     * detached from its suite and deleted together with its metrics, and the suite's score warnings are refreshed.
     */
    @Transactional("metaTransactionManager")
    public void delete(UUID id) {
        log.info("Deleting Metric Set {}", id);
        final MetricSet set = metricSetRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
        final List<MetricSetDependent> owners = metricSetRepository.findDependents(id);

        if (set.getVisibility() == MetricSetVisibility.PUBLIC) {
            if (!owners.isEmpty()) {
                throw setInUse(id, owners);
            }
            deletePublicSet(id);
            return;
        }

        deletePrivateSet(id, owners);
    }

    /**
     * Replaces the PUBLIC sets attached to the suite with exactly the requested ones; the suite's PRIVATE set is
     * neither detached by omission nor required in the list (naming the suite's own PRIVATE set is a no-op).
     * Locks, in order: the requested and currently attached sets by ascending id, then the suite. Afterwards the
     * suite's score-reference warnings are refreshed against the new union. Idempotent.
     *
     * @return the ids of all sets now attached to the suite, ascending
     * @throws ValidationException duplicate ids, or more than {@code MAX_ATTACHED_PUBLIC_METRIC_SETS} PUBLIC sets
     * @throws EntityNotFoundException unknown suite or set
     * @throws MetricSetRuleException {@code PRIVATE_METRIC_SET_ALREADY_ATTACHED} or {@code METRIC_NAME_COLLISION}
     */
    @Transactional("metaTransactionManager")
    public List<UUID> replaceAttachedPublicSets(UUID suiteId, List<UUID> requestedIds) {
        log.info("Replacing PUBLIC metric sets of test suite {} with {} set(s)", suiteId, requestedIds.size());
        final Set<UUID> requested = new LinkedHashSet<>(requestedIds);
        if (requested.size() != requestedIds.size()) {
            throw new ValidationException("metricSetIds must not contain duplicates");
        }
        suiteProvider.getSuite(suiteId);

        final Set<UUID> toLock = new HashSet<>(requested);
        metricSetRepository.findAttachedSets(suiteId).forEach(set -> toLock.add(set.getId()));
        final Map<UUID, MetricSet> locked = collisionChecker.lockSets(toLock).stream()
                .collect(Collectors.toMap(MetricSet::getId, Function.identity()));
        requested.stream().filter(id -> !locked.containsKey(id)).findFirst().ifPresent(missing -> {
            throw notFound(missing);
        });
        suiteProvider.lockSuite(suiteId);

        final List<MetricSet> attachedNow = metricSetRepository.findAttachedSets(suiteId);
        final Set<UUID> attachedIds = attachedNow.stream().map(MetricSet::getId).collect(Collectors.toSet());
        final Set<UUID> requestedPublic = new LinkedHashSet<>();
        final Set<UUID> requestedUnattachedPrivate = new LinkedHashSet<>();
        for (UUID id : requested) {
            if (locked.get(id).getVisibility() == MetricSetVisibility.PUBLIC) {
                requestedPublic.add(id);
            } else if (!attachedIds.contains(id)) {
                assertPrivateSetNotAttachedElsewhere(id);
                requestedUnattachedPrivate.add(id);
            }
        }
        if (requestedPublic.size() > ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS) {
            throw new ValidationException("A test suite can have at most "
                    + ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS + " PUBLIC metric sets attached (requested "
                    + requestedPublic.size() + ")");
        }

        final Set<UUID> resulting = new TreeSet<>(requestedPublic);
        resulting.addAll(requestedUnattachedPrivate);
        attachedNow.stream()
                .filter(set -> set.getVisibility() == MetricSetVisibility.PRIVATE)
                .forEach(set -> resulting.add(set.getId()));
        collisionChecker.assertNoCollisionAcross(suiteId, resulting);

        attachedNow.stream()
                .filter(set -> set.getVisibility() == MetricSetVisibility.PUBLIC)
                .filter(set -> !requestedPublic.contains(set.getId()))
                .forEach(set -> metricSetRepository.detach(suiteId, set.getId()));
        resulting.stream()
                .filter(id -> !attachedIds.contains(id))
                .forEach(id -> metricSetRepository.attach(suiteId, id));

        suiteProvider.refreshScoreWarnings(suiteId);
        return List.copyOf(resulting);
    }

    /**
     * The suite's PRIVATE set, created and attached on first use (named {@code METRIC_SET_<its own id>}). A suite
     * has at most one private set; after the previous one was published or deleted this creates a new one.
     */
    @Transactional("metaTransactionManager")
    public MetricSet findOrCreatePrivateSet(UUID suiteId, Jwt jwt) {
        return metricSetRepository
                .findAttachedPrivateSet(suiteId)
                .orElseGet(() -> createPrivateSetFor(suiteId, authorResolver.getCreatedBy(jwt)));
    }

    /**
     * Creates the suite's PRIVATE set (named {@code METRIC_SET_<its own id>}) and attaches it. The caller has
     * checked that the suite has none; the DB trigger closes the race.
     */
    @Transactional("metaTransactionManager")
    public MetricSet createPrivateSetFor(UUID suiteId, String createdBy) {
        final UUID id = UUID.randomUUID();
        final MetricSet created = metricSetRepository.create(MetricSet.builder()
                .id(id)
                .name(PRIVATE_SET_NAME_PREFIX + id)
                .visibility(MetricSetVisibility.PRIVATE)
                .createdBy(createdBy)
                .build());
        metricSetRepository.attach(suiteId, id);
        log.info("Created private metric set {} for test suite {}", id, suiteId);
        return created;
    }

    /**
     * Deletes the set when it is PRIVATE and has no metric definitions left (what happens after the last metric of
     * a suite's private set is deleted through the suite endpoint). Anything else is left alone: an emptied PUBLIC
     * set is still referenced by other suites.
     */
    @Transactional("metaTransactionManager")
    public void deletePrivateSetIfEmpty(UUID setId) {
        metricSetRepository
                .findByIdForUpdate(setId)
                .filter(set -> set.getVisibility() == MetricSetVisibility.PRIVATE)
                .filter(set -> metricDefinitionRepository.countByMetricSetId(setId) == 0)
                .ifPresent(set -> deletePrivateSet(setId, metricSetRepository.findDependents(setId)));
    }

    /** Removes the suite's PRIVATE set with its metrics ahead of the suite's own deletion; PUBLIC sets are kept. */
    @Transactional("metaTransactionManager")
    public void deletePrivateSetOf(UUID suiteId) {
        metricSetRepository.findAttachedPrivateSet(suiteId).ifPresent(set -> {
            metricSetRepository.findByIdForUpdate(set.getId());
            metricSetRepository.detach(suiteId, set.getId());
            metricSetRepository.deleteById(set.getId());
        });
    }

    /**
     * Publishes a set: PUBLIC with optionally a new name and description in one atomic write. A no-op (already
     * PUBLIC, nothing changes) does not bump the version.
     */
    @Transactional("metaTransactionManager")
    public MetricSetResponseDto publish(UUID id, MetricSetPublishRequestDto dto) {
        log.info("Publishing Metric Set {}", id);
        final MetricSet set = metricSetRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));

        final String name = StringUtils.isNotBlank(dto.getName()) ? dto.getName() : set.getName();
        final String description = dto.getDescription() != null ? dto.getDescription() : set.getDescription();
        final boolean unchanged = set.getVisibility() == MetricSetVisibility.PUBLIC
                && name.equals(set.getName())
                && Objects.equals(description, set.getDescription());
        if (unchanged) {
            return metricSetMapper.toDto(set);
        }

        try {
            metricSetRepository.updateVisibilityAndMetadata(
                    id, MetricSetVisibility.PUBLIC, name, description, transactionTimestampContext.getTimestamp());
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, name);
            throw ex;
        }
        return reload(id);
    }

    private void deletePrivateSet(UUID id, List<MetricSetDependent> owners) {
        for (MetricSetDependent owner : owners) {
            suiteProvider.lockSuite(owner.getId());
            metricSetRepository.detach(owner.getId(), id);
        }
        metricSetRepository.deleteById(id);
        for (MetricSetDependent owner : owners) {
            suiteProvider.refreshScoreWarnings(owner.getId());
        }
    }

    private void assertPrivateSetNotAttachedElsewhere(UUID id) {
        if (metricSetRepository.countDependents(id) > 0) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.PRIVATE_METRIC_SET_ALREADY_ATTACHED,
                    MetricSetRuleException.PRIVATE_METRIC_SET_ALREADY_ATTACHED_MESSAGE);
        }
    }

    private void deletePublicSet(UUID id) {
        try {
            metricSetRepository.deleteById(id);
        } catch (DataIntegrityViolationException ex) {
            // Race with an attach that slipped in after the dependents read: report the same 409.
            final List<MetricSetDependent> raced = metricSetRepository.findDependents(id);
            if (!raced.isEmpty()) {
                throw setInUse(id, raced);
            }
            throw ex;
        }
    }

    private void assertSuiteHasNoPrivateSet(UUID suiteId, UUID exceptSetId) {
        final boolean hasOther = metricSetRepository
                .findAttachedPrivateSet(suiteId)
                .filter(existing -> !existing.getId().equals(exceptSetId))
                .isPresent();
        if (hasOther) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.SUITE_ALREADY_HAS_PRIVATE_METRIC_SET,
                    MetricSetRuleException.SUITE_ALREADY_HAS_PRIVATE_METRIC_SET_MESSAGE);
        }
    }

    private void validateVisibilityBinding(MetricSetRequestDto dto) {
        final MetricSetVisibility visibility = dto.getVisibility();
        if (visibility == null) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.VALIDATION_ERROR, "Metric set visibility is required on create");
        }
        if (visibility == MetricSetVisibility.PRIVATE && dto.getBindToSuiteId() == null) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.PRIVATE_METRIC_SET_REQUIRES_SUITE_BINDING,
                    "PRIVATE metric sets require bindToSuiteId on create");
        }
        if (visibility == MetricSetVisibility.PUBLIC && dto.getBindToSuiteId() != null) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.PUBLIC_METRIC_SET_FORBIDS_SUITE_BINDING,
                    "PUBLIC metric sets do not accept bindToSuiteId on create");
        }
    }

    private MetricSet requireSet(UUID id) {
        return metricSetRepository.findById(id).orElseThrow(() -> notFound(id));
    }

    private MetricSetResponseDto reload(UUID id) {
        return metricSetMapper.toDto(metricSetRepository.findById(id).orElseThrow(() -> notFound(id)));
    }

    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Metric set not found with id: " + id);
    }

    private static InvalidOperationException setInUse(UUID id, List<MetricSetDependent> dependents) {
        final String names =
                dependents.stream().map(MetricSetDependent::getName).collect(Collectors.joining(", "));
        return new InvalidOperationException("Metric set " + id + " cannot be deleted because it is attached to "
                + dependents.size() + " test suite(s): " + names);
    }

    private static void rethrowDuplicateName(DataIntegrityViolationException ex, String name) {
        UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                ex, "A metric set with name '" + name + "' already exists", name);
    }
}
