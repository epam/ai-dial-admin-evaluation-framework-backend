package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only view of the Metric Set domain for the suite responses: which sets are attached to a suite. Kept separate
 * from {@link MetricSetService} so read paths do not pull in the write-side dependencies.
 *
 * <p>Invariant: depends only on repositories and MUST NOT grow sibling-service dependencies.
 */
@Service
@LogExecution
@RequiredArgsConstructor
public class MetricSetQueryService {

    private final MetricSetRepository metricSetRepository;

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
}
