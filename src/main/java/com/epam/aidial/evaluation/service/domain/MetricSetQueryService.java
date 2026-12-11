package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Narrow read-only facade onto the Metric Set domain for sibling services (suite service, run job, validation).
 * Exists for the same reason as {@link DatasetQueryService}: callers satisfy the cross-domain rule without
 * injecting {@code MetricSetService}, which would form a cycle.
 *
 * <p>Invariant: depends only on repositories and MUST NOT grow sibling-service dependencies.
 */
@Service
@LogExecution
@RequiredArgsConstructor
public class MetricSetQueryService {

    private final MetricSetRepository metricSetRepository;
    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public boolean existsById(UUID id) {
        return metricSetRepository.existsById(id);
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public Optional<MetricSetVisibility> getVisibility(UUID id) {
        return metricSetRepository.findById(id).map(MetricSet::getVisibility);
    }

    /** Ids of every set attached to the suite (PUBLIC and PRIVATE), ascending. */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<UUID> getAttachedSetIds(UUID testSuiteId) {
        return metricSetRepository.findAttachedSets(testSuiteId).stream()
                .map(MetricSet::getId)
                .toList();
    }

    /** Attached set ids per suite for a page of suites, in one query; suites without sets are absent. */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public Map<UUID, List<UUID>> getAttachedSetIds(Collection<UUID> testSuiteIds) {
        return metricSetRepository.findAttachedSetIdsBySuiteIds(testSuiteIds);
    }

    /** The suite's PRIVATE set, if it has one (at most one). */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public Optional<MetricSet> findAttachedPrivateSet(UUID testSuiteId) {
        return metricSetRepository.findAttachedPrivateSet(testSuiteId);
    }

    /** Names of all metric definitions across the suite's attached sets (any enabled/valid state). */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public Set<String> getMetricNames(UUID testSuiteId) {
        return metricDefinitionRepository.findNamesByTestSuiteId(testSuiteId);
    }
}
