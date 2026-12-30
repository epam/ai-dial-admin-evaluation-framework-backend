package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.exception.InvalidFilterException;
import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.MetricDeclarationVersion;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import com.epam.aidial.evaluation.data.db.repository.MetricDeclarationVersionRepository;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.runner.util.ValidationWarningsSerializer;
import com.epam.aidial.evaluation.service.domain.dto.MetricDefinitionWriteResult;
import com.epam.aidial.evaluation.service.domain.dto.MetricParameterBindingDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.dto.page.PageResponseMapper;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.FilterValidationException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationDetector;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMetricDefinitionMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Metric definition CRUD scoped to a Metric Set ({@code /api/v1/metric-sets/{setId}/metric-definitions}).
 *
 * <p>Writes run hard validation (declaration/version consistency, no duplicate binding properties, JSONata
 * {@code condition} syntax; the {@code ::} name rule is a request-DTO constraint) and store the suite-independent
 * validation result on the row. Binding references to test case or response columns are checked per suite, in the
 * context of each attached suite, not here.
 *
 * <p>Writes take no explicit row lock (the set's {@code version} bump locks the set row until commit, so writers of
 * one set queue). A create or rename checks the name against the other sets of every suite the set is
 * attached to (one query, PUBLIC and PRIVATE sets alike; best-effort, so a concurrent clash is still flagged on the
 * suite's metrics and refused at run creation). A metric written into a PUBLIC set must not reference EF-managed
 * files, suite or dataset ({@link MetricSetFileRefGuard}). Reads report the suite-independent validity recomputed
 * from the metric's current state, not the stored flag. Every write bumps the set's {@code version}, guarded by the client's
 * optional {@code If-Match} ({@code expectedVersion}), and refreshes the attached suites' score warnings.
 */
@Slf4j
@Service
@LogExecution
@RequiredArgsConstructor
public class MetricSetMetricDefinitionService {

    private final TestSuiteMetricDefinitionRepository repository;
    private final MetricSetRepository metricSetRepository;
    private final MetricDeclarationVersionRepository metricDeclarationVersionRepository;
    private final TestSuiteMetricDefinitionMapper mapper;
    private final SortParser sortParser;
    private final FilterParser filterParser;
    private final MetricDefinitionValidationService metricDefinitionValidationService;
    private final ValidationWarningsSerializer warningsSerializer;
    private final ConditionExpressionEvaluator conditionExpressionEvaluator;
    private final MetricNameCollisionChecker collisionChecker;
    private final MetricSetUsageChecker usageChecker;
    private final MetricSetDependents dependents;
    private final MetricSetFileRefGuard fileRefGuard;
    private final SuiteMetricContextValidator contextValidator;

    /**
     * @param expectedVersion the set version from the client's {@code If-Match}, or {@code null} for no check
     * @throws VersionConflictException {@code expectedVersion} does not match the set's version
     */
    @Transactional("metaTransactionManager")
    public MetricDefinitionWriteResult create(
            UUID metricSetId, TestSuiteMetricDefinitionRequestDto dto, Long expectedVersion) {
        log.info("Creating metric definition '{}' in metric set {}", dto.getName(), metricSetId);
        final MetricSet set = requireSet(metricSetId, expectedVersion);
        final ValidationResult result = validateHard(dto);

        collisionChecker.assertNameFreeForWrite(metricSetId, dto.getName());

        final TestSuiteMetricDefinition entity = mapper.toEntityForSet(dto, metricSetId);
        assertShareableIfPublic(set, entity);
        applyValidation(entity, result);
        final TestSuiteMetricDefinition saved;
        try {
            saved = repository.save(entity);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, dto.getName());
            throw ex;
        }
        final long version = bumpVersion(metricSetId, expectedVersion);
        dependents.refreshScoreWarnings(metricSetId);
        return new MetricDefinitionWriteResult(
                mapper.toDto(repository
                        .findByIdAndMetricSetId(saved.getId(), metricSetId)
                        .orElseThrow()),
                version);
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public TestSuiteMetricDefinitionResponseDto getById(UUID metricSetId, UUID id) {
        final TestSuiteMetricDefinitionResponseDto dto = repository
                .findByIdAndMetricSetId(id, metricSetId)
                .map(mapper::toDto)
                .orElseThrow(() -> metricNotFound(id));
        applySuiteIndependentValidity(List.of(dto));
        return dto;
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public PageResponseDto<TestSuiteMetricDefinitionResponseDto> list(
            UUID metricSetId, int page, int size, List<String> sort, List<String> filter, boolean includeTotalCount) {
        requireSet(metricSetId);
        final PageRequest pageRequest = PageRequest.builder()
                .page(page)
                .size(size)
                .sort(sortParser.parse(sort != null ? sort : List.of()))
                .build();
        final List<FilterCondition> filters = filterParser.parse(filter != null ? filter : List.of());
        try {
            final Page<TestSuiteMetricDefinition> result =
                    repository.findAllByMetricSetId(metricSetId, pageRequest, filters, includeTotalCount);
            final PageResponseDto<TestSuiteMetricDefinitionResponseDto> response =
                    PageResponseMapper.from(result, mapper::toDto, includeTotalCount);
            applySuiteIndependentValidity(response.getContent());
            return response;
        } catch (InvalidFilterException ex) {
            throw new FilterValidationException(ex.getMessage(), ex.getDetails());
        }
    }

    /**
     * @param expectedVersion the set version from the client's {@code If-Match}, or {@code null} for no check
     * @throws VersionConflictException {@code expectedVersion} does not match the set's version
     */
    @Transactional("metaTransactionManager")
    public MetricDefinitionWriteResult update(
            UUID metricSetId, UUID id, TestSuiteMetricDefinitionRequestDto dto, Long expectedVersion) {
        log.info("Updating metric definition {} in metric set {}", id, metricSetId);
        final MetricSet set = requireSet(metricSetId, expectedVersion);
        final ValidationResult result = validateHard(dto);

        final TestSuiteMetricDefinition existing =
                repository.findByIdAndMetricSetId(id, metricSetId).orElseThrow(() -> metricNotFound(id));
        if (!existing.getName().equals(dto.getName())) {
            guardSharedMetrics(set, existing.getName());
        }
        if (!existing.getName().equalsIgnoreCase(dto.getName())) {
            collisionChecker.assertNameFreeForWrite(metricSetId, dto.getName());
        }

        mapper.update(existing, dto);
        assertShareableIfPublic(set, existing);
        applyValidation(existing, result);
        try {
            repository.update(existing);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, dto.getName());
            throw ex;
        }
        final long version = bumpVersion(metricSetId, expectedVersion);
        dependents.refreshScoreWarnings(metricSetId);
        return new MetricDefinitionWriteResult(
                mapper.toDto(repository.findByIdAndMetricSetId(id, metricSetId).orElseThrow()), version);
    }

    /**
     * Deletes the metric definition. An emptied set is kept: for a PUBLIC set other suites reference it, and an
     * emptied PRIVATE set is only dropped by the suite-scoped alias, never here.
     *
     * @param expectedVersion the set version from the client's {@code If-Match}, or {@code null} for no check
     * @return the set's version after the delete
     * @throws VersionConflictException {@code expectedVersion} does not match the set's version
     */
    @Transactional("metaTransactionManager")
    public long delete(UUID metricSetId, UUID id, Long expectedVersion) {
        log.info("Deleting metric definition {} from metric set {}", id, metricSetId);
        final MetricSet set = requireSet(metricSetId, expectedVersion);
        final TestSuiteMetricDefinition existing =
                repository.findByIdAndMetricSetId(id, metricSetId).orElseThrow(() -> metricNotFound(id));
        guardSharedMetrics(set, existing.getName());
        repository.deleteById(id);
        final long version = bumpVersion(metricSetId, expectedVersion);
        dependents.refreshScoreWarnings(metricSetId);
        return version;
    }

    /**
     * Removing or renaming a metric of a PUBLIC set is refused while an attached suite's score references it.
     * PRIVATE sets are not guarded: the one suite that owns them is refreshed instead.
     */
    private void guardSharedMetrics(MetricSet set, String goneName) {
        if (set.getVisibility() == MetricSetVisibility.PUBLIC) {
            usageChecker.assertNotReferenced(set.getId(), Set.of(goneName));
        }
    }

    private ValidationResult validateHard(TestSuiteMetricDefinitionRequestDto dto) {
        final MetricDeclarationVersion version = metricDeclarationVersionRepository
                .findByIdAndMetricDeclarationId(dto.getMetricDeclarationVersionId(), dto.getMetricDeclarationId())
                .orElseThrow(() -> new EntityNotFoundException(
                        "Metric declaration version not found with id: " + dto.getMetricDeclarationVersionId()
                                + " for metric declaration: " + dto.getMetricDeclarationId()));

        checkNoDuplicateProperties(dto.getConfigBindings(), "configBindings");
        checkNoDuplicateProperties(dto.getInputBindings(), "inputBindings");
        conditionExpressionEvaluator.validate(dto.getCondition());

        return metricDefinitionValidationService.validateWithoutSuiteContext(
                dto.getConfigBindings(),
                dto.getInputBindings(),
                version.getConfigSchema(),
                version.getInputSchema(),
                version.getOutputSchema());
    }

    private void applyValidation(TestSuiteMetricDefinition entity, ValidationResult result) {
        entity.setValid(result.isValid());
        entity.setValidationWarnings(warningsSerializer.serializeWarnings(result.getWarnings()));
    }

    /**
     * Replaces each metric's stored validity with its suite-independent validity recomputed now, so legacy rows
     * (stored verdict included the old suite-context checks) read correctly. Suite-context validity is reported by the
     * suite-scoped endpoints.
     */
    private void applySuiteIndependentValidity(List<TestSuiteMetricDefinitionResponseDto> dtos) {
        if (dtos.isEmpty()) {
            return;
        }
        final Map<UUID, AggregatedMetricDefinition> aggregated =
                repository
                        .findAggregatedByIds(dtos.stream()
                                .map(TestSuiteMetricDefinitionResponseDto::getId)
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(AggregatedMetricDefinition::getId, Function.identity()));
        for (TestSuiteMetricDefinitionResponseDto dto : dtos) {
            final AggregatedMetricDefinition tsmd = aggregated.get(dto.getId());
            if (tsmd != null) {
                final ValidationResult result = contextValidator.validateSuiteIndependent(tsmd);
                dto.setValid(result.isValid());
                dto.setValidationWarnings(result.getWarnings());
            }
        }
    }

    /** A PUBLIC set is shared by many suites, so its metrics must not depend on EF-managed (suite or dataset) files. */
    private void assertShareableIfPublic(MetricSet set, TestSuiteMetricDefinition entity) {
        if (set.getVisibility() == MetricSetVisibility.PUBLIC) {
            fileRefGuard.assertShareable(entity.getName(), entity.getConfigBindings(), entity.getInputBindings());
        }
    }

    /** The set, after an early {@code If-Match} check; {@link #bumpVersion} closes the remaining race. */
    private MetricSet requireSet(UUID metricSetId, Long expectedVersion) {
        final MetricSet set = requireSet(metricSetId);
        if (expectedVersion != null && !expectedVersion.equals(set.getVersion())) {
            throw new VersionConflictException(
                    "Metric set version conflict: expected " + expectedVersion + " but current is " + set.getVersion(),
                    metricSetId,
                    expectedVersion);
        }
        return set;
    }

    private MetricSet requireSet(UUID metricSetId) {
        return metricSetRepository
                .findById(metricSetId)
                .orElseThrow(() -> new EntityNotFoundException("Metric set not found with id: " + metricSetId));
    }

    private long bumpVersion(UUID metricSetId, Long expectedVersion) {
        try {
            return metricSetRepository.bumpVersion(metricSetId, expectedVersion);
        } catch (OptimisticLockException ex) {
            throw new VersionConflictException(ex.getMessage(), metricSetId, expectedVersion);
        }
    }

    private static EntityNotFoundException metricNotFound(UUID id) {
        return new EntityNotFoundException("Metric definition not found with id: " + id);
    }

    private static void rethrowDuplicateName(DataIntegrityViolationException ex, String name) {
        UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                ex, "A metric definition with name '" + name + "' already exists in this metric set", name);
    }

    private static void checkNoDuplicateProperties(List<MetricParameterBindingDto> bindings, String fieldName) {
        if (bindings == null || bindings.isEmpty()) {
            return;
        }
        final Set<String> seen = new HashSet<>();
        for (MetricParameterBindingDto binding : bindings) {
            if (binding != null && binding.getProperty() != null && !seen.add(binding.getProperty())) {
                throw new ValidationException("Duplicate property '" + binding.getProperty() + "' in " + fieldName);
            }
        }
    }
}
