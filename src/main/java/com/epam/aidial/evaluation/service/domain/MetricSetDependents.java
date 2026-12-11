package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Reacting to a change of a Metric Set in the suites it is attached to. Metric binding validity against a suite's
 * dataset and response columns is computed per suite on read, so what has to be kept in step is each suite's
 * stored overall-score reference warnings. Like {@link MetricSetSuiteProvider} this depends only on repositories
 * and providers, never on a service.
 */
@Slf4j
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricSetDependents {

    private final MetricSetRepository metricSetRepository;
    private final MetricSetSuiteProvider suiteProvider;

    /**
     * Locks the suite rows of every suite the set is attached to, ascending by id, and returns them. Call after
     * the set rows are locked (lock order: sets, then suites) and before reading the suites' score definitions, so
     * a concurrent suite edit cannot slip a new metric reference past a guard.
     */
    public List<MetricSetDependent> lockSuites(UUID metricSetId) {
        final List<MetricSetDependent> dependents = metricSetRepository.findDependents(metricSetId);
        dependents.forEach(dependent -> suiteProvider.lockSuite(dependent.getId()));
        return dependents;
    }

    /**
     * Refreshes the score-reference warnings of every suite the set is attached to, ascending by id. One suite's
     * failure is logged with its exception and does not fail the edit or the other suites.
     */
    public void refreshScoreWarnings(UUID metricSetId) {
        for (MetricSetDependent dependent : metricSetRepository.findDependents(metricSetId)) {
            // Deliberately broad: per-suite isolation boundary, as in RevalidationService's suite fan-out.
            try {
                suiteProvider.refreshScoreWarnings(dependent.getId());
            } catch (RuntimeException e) {
                log.warn(
                        "Score warning refresh failed for suite {} after a change of metric set {}: {}",
                        dependent.getId(),
                        metricSetId,
                        e.getMessage(),
                        e);
            }
        }
    }
}
