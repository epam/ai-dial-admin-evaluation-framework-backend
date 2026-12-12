package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.exception.InvalidFilterException;
import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.service.domain.SuiteMetricContextValidator.SuiteMetricContext;
import com.epam.aidial.evaluation.service.domain.dto.AggregatedMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.dto.page.PageResponseMapper;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.FilterValidationException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMetricDefinitionMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The suite-scoped view of metric definitions ({@code /api/v1/test-suites/{id}/metric-definitions}), kept as a
 * compatibility alias over Metric Sets. A suite's metrics are the union of its attached sets' metrics.
 *
 * <ul>
 *   <li>Create appends to the suite's single PRIVATE set, creating and attaching it silently the first time (and
 *       again after it was published or deleted). Everything, including that set, rolls back when the name
 *       collides with a metric of another attached set.
 *   <li>Update and delete work on any metric of the union and delegate to the set-scoped service, so a metric of an
 *       attached PUBLIC set is edited in the shared set with its locks, guards, version bump and dependents refresh.
 *       Deleting the last metric of the PRIVATE set deletes the set.
 *   <li>Reads report each metric's validity in this suite's context; a metric's stored validity is only its
 *       suite-independent result.
 * </ul>
 */
@Slf4j
@Service
@LogExecution
@RequiredArgsConstructor
public class TestSuiteMetricDefinitionService {

    private final TestSuiteMetricDefinitionRepository repository;
    private final MetricSetRepository metricSetRepository;
    private final MetricSetService metricSetService;
    private final MetricSetMetricDefinitionService setMetricDefinitionService;
    private final MetricNameCollisionChecker collisionChecker;
    private final MetricSetSuiteProvider suiteProvider;
    private final SuiteMetricContextValidator contextValidator;
    private final TestSuiteMetricDefinitionMapper mapper;
    private final SortParser sortParser;
    private final FilterParser filterParser;

    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinitionResponseDto create(
            UUID testSuiteId, TestSuiteMetricDefinitionRequestDto dto, Jwt jwt) {
        log.info("Creating metric definition '{}' for test suite: {}", dto.getName(), testSuiteId);
        suiteProvider.getSuite(testSuiteId);

        // Lock the attached sets first (lock order: sets, then suites). The suite row is locked only when there is
        // no private set yet: a concurrent first create then waits here and, once the winner commits, reuses its
        // private set via findOrCreatePrivateSet instead of creating a second one. When a private set already
        // exists it is locked with the attached sets and no suite lock is needed.
        collisionChecker.lockSets(attachedSetIds(testSuiteId));
        if (metricSetRepository.findAttachedPrivateSet(testSuiteId).isEmpty()) {
            suiteProvider.lockSuite(testSuiteId);
        }
        final MetricSet target = metricSetService.findOrCreatePrivateSet(testSuiteId, jwt);
        final TestSuiteMetricDefinitionResponseDto created = setMetricDefinitionService.create(target.getId(), dto);
        return getById(testSuiteId, created.getId());
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public TestSuiteMetricDefinitionResponseDto getById(UUID testSuiteId, UUID id) {
        log.debug("Fetching metric definition by id: {} for suite: {}", id, testSuiteId);
        final TestSuiteMetricDefinitionResponseDto dto = repository
                .findByIdAndTestSuiteId(id, testSuiteId)
                .map(mapper::toDto)
                .orElseThrow(() -> metricNotFound(id));
        applySuiteContext(testSuiteId, List.of(dto));
        return dto;
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public AggregatedMetricDefinitionResponseDto getAggregatedById(UUID testSuiteId, UUID id) {
        log.debug("Fetching aggregated metric definition by id: {} for suite: {}", id, testSuiteId);
        return repository
                .findAggregatedByIdAndTestSuiteId(id, testSuiteId)
                .map(mapper::toAggregatedDto)
                .orElseThrow(() -> metricNotFound(id));
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<AggregatedMetricDefinitionResponseDto> listAggregated(UUID testSuiteId) {
        log.debug("Listing aggregated metric definitions for suite: {}", testSuiteId);
        return repository.findAllAggregatedByTestSuiteId(testSuiteId).stream()
                .map(mapper::toAggregatedDto)
                .toList();
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public PageResponseDto<TestSuiteMetricDefinitionResponseDto> list(
            UUID testSuiteId, int page, int size, List<String> sort, List<String> filter, boolean includeTotalCount) {
        log.debug("Listing metric definitions for suite: {}, page={}, size={}", testSuiteId, page, size);
        final PageRequest pageRequest = PageRequest.builder()
                .page(page)
                .size(size)
                .sort(sortParser.parse(sort != null ? sort : List.of()))
                .build();
        final List<FilterCondition> filters = filterParser.parse(filter != null ? filter : List.of());

        try {
            final Page<TestSuiteMetricDefinition> resultPage =
                    repository.findAll(testSuiteId, pageRequest, filters, includeTotalCount);
            final PageResponseDto<TestSuiteMetricDefinitionResponseDto> response =
                    PageResponseMapper.from(resultPage, mapper::toDto, includeTotalCount);
            applySuiteContext(testSuiteId, response.getContent());
            return response;
        } catch (InvalidFilterException ex) {
            throw new FilterValidationException(ex.getMessage(), ex.getDetails());
        }
    }

    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinitionResponseDto update(
            UUID testSuiteId, UUID id, TestSuiteMetricDefinitionRequestDto dto) {
        log.info("Updating metric definition with id: {} for suite: {}", id, testSuiteId);
        suiteProvider.getSuite(testSuiteId);
        final TestSuiteMetricDefinition existing = requireInUnion(testSuiteId, id);

        setMetricDefinitionService.update(existing.getMetricSetId(), id, dto);
        return getById(testSuiteId, id);
    }

    @Transactional("metaTransactionManager")
    public void delete(UUID testSuiteId, UUID id) {
        log.info("Deleting metric definition with id: {} for suite: {}", id, testSuiteId);
        suiteProvider.getSuite(testSuiteId);
        final TestSuiteMetricDefinition existing = requireInUnion(testSuiteId, id);

        setMetricDefinitionService.delete(existing.getMetricSetId(), id);
        metricSetService.deletePrivateSetIfEmpty(existing.getMetricSetId());
    }

    /**
     * The suite's metrics that may run: enabled, valid on their own and valid in this suite's context (dataset
     * schema and response-column union), across all attached sets.
     */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<AggregatedMetricDefinition> findAllEnabledAndValidAggregatedByTestSuiteId(UUID testSuiteId) {
        final List<AggregatedMetricDefinition> candidates =
                repository.findAllEnabledAndValidAggregatedByTestSuiteId(testSuiteId);
        if (candidates.isEmpty()) {
            return candidates;
        }
        final SuiteMetricContext context = contextValidator.contextOf(suiteProvider.getSuite(testSuiteId));
        return candidates.stream()
                .filter(tsmd -> contextValidator.validate(tsmd, context).isValid())
                .toList();
    }

    /** Names of all metric definitions across the suite's attached sets (any enabled/valid state). */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public Set<String> findNamesByTestSuiteId(UUID testSuiteId) {
        return repository.findNamesByTestSuiteId(testSuiteId);
    }

    /** Replaces each metric's stored (suite-independent) validity with its validity in this suite's context. */
    private void applySuiteContext(UUID testSuiteId, List<TestSuiteMetricDefinitionResponseDto> dtos) {
        if (dtos.isEmpty()) {
            return;
        }
        final TestSuite suite = suiteProvider.getSuite(testSuiteId);
        final Map<UUID, ValidationResult> results =
                contextValidator.validateAll(suite, repository.findAllAggregatedByTestSuiteId(testSuiteId));
        for (TestSuiteMetricDefinitionResponseDto dto : dtos) {
            final ValidationResult result = results.get(dto.getId());
            if (result != null) {
                dto.setValid(result.isValid());
                dto.setValidationWarnings(result.getWarnings());
            }
        }
    }

    private TestSuiteMetricDefinition requireInUnion(UUID testSuiteId, UUID id) {
        return repository.findByIdAndTestSuiteId(id, testSuiteId).orElseThrow(() -> metricNotFound(id));
    }

    private List<UUID> attachedSetIds(UUID testSuiteId) {
        return metricSetRepository.findAttachedSets(testSuiteId).stream()
                .map(MetricSet::getId)
                .collect(Collectors.toList());
    }

    private static EntityNotFoundException metricNotFound(UUID id) {
        return new EntityNotFoundException("Metric definition not found with id: " + id);
    }
}
