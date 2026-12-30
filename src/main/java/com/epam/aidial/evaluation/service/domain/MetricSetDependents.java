package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Reacting to a change of a Metric Set in the suites it is attached to. Metric binding validity against a suite's
 * dataset and response columns is computed per suite on read, so what has to be kept in step is each suite's
 * stored overall-score reference warnings. Like {@link MetricSetSuiteProvider} this depends only on repositories
 * and providers, never on a service.
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricSetDependents {

    private final MetricSetRepository metricSetRepository;
    private final MetricSetSuiteProvider suiteProvider;

    /**
     * Refreshes the score-reference warnings of every suite the set is attached to, ascending by id, in the
     * caller's transaction. A failure for any suite fails the whole edit: the refresh writes to the suite rows, and
     * a failed SQL statement aborts the PostgreSQL transaction, so one suite's failure cannot be isolated from the
     * edit or from the other suites.
     */
    public void refreshScoreWarnings(UUID metricSetId) {
        for (MetricSetDependent dependent : metricSetRepository.findDependents(metricSetId)) {
            suiteProvider.refreshScoreWarnings(dependent.getId());
        }
    }
}
