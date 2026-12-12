package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.exception.InvalidFilterException;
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
import com.epam.aidial.evaluation.service.domain.dto.MetricParameterBindingDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.dto.page.PageResponseMapper;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.FilterValidationException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationDetector;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMetricDefinitionMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
 * <p>Writes take no row locks: a create or rename in a PRIVATE set checks the name against the suite's other sets
 * (best-effort); a PUBLIC set is not checked, to avoid querying every dependent suite. A clash is flagged on the
 * suite's metrics and refused at run creation. The set's {@code version} is bumped. The attached suites' score warnings are refreshed after each write.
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

    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinitionResponseDto create(UUID metricSetId, TestSuiteMetricDefinitionRequestDto dto) {
        log.info("Creating metric definition '{}' in metric set {}", dto.getName(), metricSetId);
        final MetricSet set = requireSet(metricSetId);
        final ValidationResult result = validateHard(dto);

        assertNameFreeForWrite(set, dto.getName());

        final TestSuiteMetricDefinition entity = mapper.toEntityForSet(dto, metricSetId);
        applyValidation(entity, result);
        final TestSuiteMetricDefinition saved;
        try {
            saved = repository.save(entity);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, dto.getName());
            throw ex;
        }
        metricSetRepository.bumpVersion(metricSetId);
        dependents.refreshScoreWarnings(metricSetId);
        return mapper.toDto(
                repository.findByIdAndMetricSetId(saved.getId(), metricSetId).orElseThrow());
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public TestSuiteMetricDefinitionResponseDto getById(UUID metricSetId, UUID id) {
        return repository
                .findByIdAndMetricSetId(id, metricSetId)
                .map(mapper::toDto)
                .orElseThrow(() -> metricNotFound(id));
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
            return PageResponseMapper.from(result, mapper::toDto, includeTotalCount);
        } catch (InvalidFilterException ex) {
            throw new FilterValidationException(ex.getMessage(), ex.getDetails());
        }
    }

    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinitionResponseDto update(
            UUID metricSetId, UUID id, TestSuiteMetricDefinitionRequestDto dto) {
        log.info("Updating metric definition {} in metric set {}", id, metricSetId);
        final MetricSet set = requireSet(metricSetId);
        final ValidationResult result = validateHard(dto);

        final TestSuiteMetricDefinition existing =
                repository.findByIdAndMetricSetId(id, metricSetId).orElseThrow(() -> metricNotFound(id));
        if (!existing.getName().equals(dto.getName())) {
            guardSharedMetrics(set, existing.getName());
        }
        if (!existing.getName().equalsIgnoreCase(dto.getName())) {
            assertNameFreeForWrite(set, dto.getName());
        }

        mapper.update(existing, dto);
        applyValidation(existing, result);
        try {
            repository.update(existing);
        } catch (DataIntegrityViolationException ex) {
            rethrowDuplicateName(ex, dto.getName());
            throw ex;
        }
        metricSetRepository.bumpVersion(metricSetId);
        dependents.refreshScoreWarnings(metricSetId);
        return mapper.toDto(repository.findByIdAndMetricSetId(id, metricSetId).orElseThrow());
    }

    /**
     * Deletes the metric definition. An emptied set is kept: for a PUBLIC set other suites reference it, and an
     * emptied PRIVATE set is only dropped by the suite-scoped alias, never here.
     */
    @Transactional("metaTransactionManager")
    public void delete(UUID metricSetId, UUID id) {
        log.info("Deleting metric definition {} from metric set {}", id, metricSetId);
        final MetricSet set = requireSet(metricSetId);
        final TestSuiteMetricDefinition existing =
                repository.findByIdAndMetricSetId(id, metricSetId).orElseThrow(() -> metricNotFound(id));
        guardSharedMetrics(set, existing.getName());
        repository.deleteById(id);
        metricSetRepository.bumpVersion(metricSetId);
        dependents.refreshScoreWarnings(metricSetId);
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
     * Name pre-check against the sibling sets of the suites the set is attached to. Only a PRIVATE set (one suite) is
     * checked: for a PUBLIC set shared by many suites it would query every dependent suite on each write, so a
     * clash there is surfaced by the dependents endpoint (client warns before editing), the read-time duplicate flag
     * on the suite's metrics and the {@code createRun} guard instead.
     */
    private void assertNameFreeForWrite(MetricSet set, String name) {
        if (set.getVisibility() == MetricSetVisibility.PRIVATE) {
            collisionChecker.assertNameFreeForWrite(set.getId(), name);
        }
    }

    private MetricSet requireSet(UUID metricSetId) {
        return metricSetRepository
                .findById(metricSetId)
                .orElseThrow(() -> new EntityNotFoundException("Metric set not found with id: " + metricSetId));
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
