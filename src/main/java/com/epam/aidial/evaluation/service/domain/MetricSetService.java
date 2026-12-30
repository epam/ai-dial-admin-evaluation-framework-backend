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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
 * <p>Concurrency: edits of one set are guarded by its optimistic {@code version}, the PRIVATE-set invariants by a DB
 * trigger that locks the set row on every attach (and the suite row for a PRIVATE set), and the cross-set name rule
 * is checked best-effort (see {@link MetricNameCollisionChecker}). The only lock taken in Java is on the suite row
 * while its private set is created on first use ({@link #findOrCreatePrivateSet}); set rows are never locked
 * explicitly. A suite is only reached through {@link MetricSetSuiteProvider}, never through {@code TestSuiteService}.
 *
 * <p>Explicit attachment changes (create-and-bind, replace, delete of a PRIVATE set) bump the suite's
 * {@code version}. The private set created or dropped implicitly by the legacy
 * {@code /test-suites/{id}/metric-definitions} endpoints does not, so those clients' suite {@code ETag}s stay valid.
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
    private final MetricNameCollisionChecker collisionChecker;
    private final MetricSetFileRefGuard fileRefGuard;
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
                suiteProvider.bumpVersion(dto.getBindToSuiteId(), null);
            }
            return metricSetMapper.toDto(saved);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, entity.getName());
            throw ex;
        }
    }

    /**
     * Updates name and description under the {@code If-Match} version and the optimistic {@code version} guard.
     * Metric content is edited through the metric-definition endpoints, so no suite needs refreshing here.
     */
    @Transactional("metaTransactionManager")
    public MetricSetResponseDto update(UUID id, MetricSetRequestDto dto, Long expectedVersion) {
        log.info("Updating Metric Set {}", id);
        final MetricSet existing = metricSetRepository.findById(id).orElseThrow(() -> notFound(id));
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
        return metricSetMapper.toDto(updated);
    }

    /**
     * Deletes a set. A PUBLIC set with dependents is rejected (409 {@code INVALID_OPERATION}); a PRIVATE set is
     * detached from its suite and deleted together with its metrics, and the suite's score warnings are refreshed
     * and its {@code version} bumped.
     */
    @Transactional("metaTransactionManager")
    public void delete(UUID id) {
        log.info("Deleting Metric Set {}", id);
        final MetricSet set = metricSetRepository.findById(id).orElseThrow(() -> notFound(id));
        final List<MetricSetDependent> owners = metricSetRepository.findDependents(id);

        if (set.getVisibility() == MetricSetVisibility.PUBLIC) {
            if (!owners.isEmpty()) {
                throw setInUse(id, owners);
            }
            deletePublicSet(id);
            return;
        }

        removePrivateSet(id, owners);
        for (MetricSetDependent owner : owners) {
            suiteProvider.refreshScoreWarnings(owner.getId());
            suiteProvider.bumpVersion(owner.getId(), null);
        }
    }

    /**
     * Replaces the PUBLIC sets attached to the suite with exactly the requested ones; the suite's PRIVATE set is
     * neither detached by omission nor required in the list (naming the suite's own PRIVATE set is a no-op).
     * Afterwards the suite's score-reference warnings are refreshed against the new union and, when the attachments
     * changed, the suite's {@code version} is bumped. Idempotent.
     *
     * @param expectedVersion the suite version from the client's {@code If-Match}, or {@code null} for no check
     * @return the ids of all sets now attached to the suite, ascending
     * @throws ValidationException duplicate ids, a PRIVATE set of no suite, or more than
     *     {@code MAX_ATTACHED_PUBLIC_METRIC_SETS} PUBLIC sets
     * @throws EntityNotFoundException unknown suite or set
     * @throws VersionConflictException {@code expectedVersion} does not match the suite's version, or the suite
     *     changed concurrently while this replace ran (the bump is always guarded by the version it read)
     * @throws MetricSetRuleException {@code PRIVATE_METRIC_SET_ALREADY_ATTACHED} or {@code METRIC_NAME_COLLISION}
     */
    @Transactional("metaTransactionManager")
    public List<UUID> replaceAttachedPublicSets(UUID suiteId, List<UUID> requestedIds, Long expectedVersion) {
        log.info("Replacing PUBLIC metric sets of test suite {} with {} set(s)", suiteId, requestedIds.size());
        final Set<UUID> requested = new LinkedHashSet<>(requestedIds);
        if (requested.size() != requestedIds.size()) {
            throw new ValidationException("metricSetIds must not contain duplicates");
        }
        final Long currentVersion = suiteProvider.getSuite(suiteId).getVersion();
        if (expectedVersion != null && !expectedVersion.equals(currentVersion)) {
            throw new VersionConflictException(
                    "Test suite version conflict: expected " + expectedVersion + " but current is " + currentVersion,
                    suiteId,
                    expectedVersion);
        }

        final Map<UUID, MetricSet> loaded = metricSetRepository.findAllByIds(requested).stream()
                .collect(Collectors.toMap(MetricSet::getId, Function.identity()));
        requested.stream().filter(id -> !loaded.containsKey(id)).findFirst().ifPresent(missing -> {
            throw notFound(missing);
        });

        final List<MetricSet> attachedNow = metricSetRepository.findAttachedSets(suiteId);
        final Set<UUID> attachedIds = attachedNow.stream().map(MetricSet::getId).collect(Collectors.toSet());
        final Set<UUID> requestedPublic = new LinkedHashSet<>();
        for (UUID id : requested) {
            if (loaded.get(id).getVisibility() == MetricSetVisibility.PUBLIC) {
                requestedPublic.add(id);
            } else if (!attachedIds.contains(id)) {
                rejectForeignPrivateSet(id);
            }
        }
        if (requestedPublic.size() > ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS) {
            throw new ValidationException("A test suite can have at most "
                    + ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS + " PUBLIC metric sets attached (requested "
                    + requestedPublic.size() + ")");
        }

        final Set<UUID> resulting = new TreeSet<>(requestedPublic);
        attachedNow.stream()
                .filter(set -> set.getVisibility() == MetricSetVisibility.PRIVATE)
                .forEach(set -> resulting.add(set.getId()));
        collisionChecker.assertNoCollisionAcross(suiteId, resulting);

        final List<UUID> toDetach = attachedNow.stream()
                .filter(set -> set.getVisibility() == MetricSetVisibility.PUBLIC)
                .map(MetricSet::getId)
                .filter(id -> !requestedPublic.contains(id))
                .toList();
        final List<UUID> toAttach =
                resulting.stream().filter(id -> !attachedIds.contains(id)).toList();
        toDetach.forEach(id -> metricSetRepository.detach(suiteId, id));
        toAttach.forEach(id -> metricSetRepository.attach(suiteId, id));

        suiteProvider.refreshScoreWarnings(suiteId);
        if (!toDetach.isEmpty() || !toAttach.isEmpty()) {
            // Guarded by the version this replace read, not only by a client If-Match: the collision check and the
            // PUBLIC cap ran against that state, so a concurrent change of the suite must fail this write (409)
            // rather than leave the union of two replaces behind.
            suiteProvider.bumpVersion(suiteId, currentVersion);
        }
        return List.copyOf(resulting);
    }

    /**
     * The suite's PRIVATE set, created and attached on first use (named {@code METRIC_SET_<its own id>}). A suite
     * has at most one private set; after the previous one was published or deleted this creates a new one.
     *
     * <p>Creation is serialized on the suite row: two concurrent first adds would otherwise both create a set and the
     * loser would fail on the private-set trigger with an error the legacy endpoints' clients cannot interpret. The
     * re-read after the lock sees a set committed by the winner (READ COMMITTED, new statement snapshot).
     */
    @Transactional("metaTransactionManager")
    public MetricSet findOrCreatePrivateSet(UUID suiteId, Jwt jwt) {
        final Optional<MetricSet> existing = metricSetRepository.findAttachedPrivateSet(suiteId);
        if (existing.isPresent()) {
            return existing.get();
        }
        suiteProvider.lockSuite(suiteId);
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
     * set is still referenced by other suites. The owner's score warnings were already refreshed by the metric delete
     * (an empty set contributes no names), and its {@code version} is not bumped (implicit, legacy-endpoint change).
     */
    @Transactional("metaTransactionManager")
    public void deletePrivateSetIfEmpty(UUID setId) {
        metricSetRepository
                .findById(setId)
                .filter(set -> set.getVisibility() == MetricSetVisibility.PRIVATE)
                .filter(set -> metricDefinitionRepository.countByMetricSetId(setId) == 0)
                .ifPresent(set -> removePrivateSet(setId, metricSetRepository.findDependents(setId)));
    }

    /** Removes the suite's PRIVATE set with its metrics ahead of the suite's own deletion; PUBLIC sets are kept. */
    @Transactional("metaTransactionManager")
    public void deletePrivateSetOf(UUID suiteId) {
        metricSetRepository.findAttachedPrivateSet(suiteId).ifPresent(set -> {
            metricSetRepository.detach(suiteId, set.getId());
            metricSetRepository.deleteById(set.getId());
        });
    }

    /**
     * Publishes a set: PUBLIC with optionally a new name and description in one atomic write. A no-op (already
     * PUBLIC, nothing changes) does not bump the version.
     *
     * @throws MetricSetRuleException {@code FILE_REFERENCE_IN_SHARED_METRIC_SET} when a metric of the set
     *     references EF-managed (suite or dataset) files
     * @throws ValidationException the owning suite already has {@code MAX_ATTACHED_PUBLIC_METRIC_SETS} PUBLIC sets
     */
    @Transactional("metaTransactionManager")
    public MetricSetResponseDto publish(UUID id, MetricSetPublishRequestDto dto) {
        log.info("Publishing Metric Set {}", id);
        final MetricSet set = metricSetRepository.findById(id).orElseThrow(() -> notFound(id));
        if (set.getVisibility() == MetricSetVisibility.PRIVATE) {
            fileRefGuard.assertSetShareable(id);
            assertOwnersHavePublicCapacity(id);
        }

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
                    id,
                    MetricSetVisibility.PUBLIC,
                    name,
                    description,
                    transactionTimestampContext.getTimestamp(),
                    set.getVersion());
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, name);
            throw ex;
        } catch (OptimisticLockException ex) {
            throw new VersionConflictException(ex.getMessage(), id, set.getVersion());
        }
        return reload(id);
    }

    /** Detaches the PRIVATE set from its owner(s) and deletes it with its metrics; no suite refresh or bump. */
    private void removePrivateSet(UUID id, List<MetricSetDependent> owners) {
        for (MetricSetDependent owner : owners) {
            metricSetRepository.detach(owner.getId(), id);
        }
        metricSetRepository.deleteById(id);
    }

    /**
     * A PRIVATE set that is not this suite's cannot be attached: 409 when it belongs to another suite, 400 when it
     * belongs to none (only PUBLIC sets are attachable).
     */
    private void rejectForeignPrivateSet(UUID id) {
        if (metricSetRepository.countDependents(id) > 0) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.PRIVATE_METRIC_SET_ALREADY_ATTACHED,
                    MetricSetRuleException.PRIVATE_METRIC_SET_ALREADY_ATTACHED_MESSAGE);
        }
        throw new ValidationException("Metric set " + id + " is PRIVATE; only PUBLIC metric sets can be attached");
    }

    /** Publishing turns the owner's private set into one more PUBLIC attachment, which must stay within the cap. */
    private void assertOwnersHavePublicCapacity(UUID setId) {
        for (MetricSetDependent owner : metricSetRepository.findDependents(setId)) {
            final long publicCount = metricSetRepository.findAttachedSets(owner.getId()).stream()
                    .filter(attached -> attached.getVisibility() == MetricSetVisibility.PUBLIC)
                    .count();
            if (publicCount >= ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS) {
                throw new ValidationException("Cannot publish metric set " + setId + ": test suite '" + owner.getName()
                        + "' already has the maximum of " + ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS
                        + " PUBLIC metric sets attached");
            }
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
