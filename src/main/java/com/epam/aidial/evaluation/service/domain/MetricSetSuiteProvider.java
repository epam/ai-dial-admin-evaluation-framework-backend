package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The Metric Set services' narrow window onto test suites. Like {@link DatasetSchemaProvider} it depends only on
 * repositories and the stateless score-warning refresher, never on {@code TestSuiteService}, which breaks the
 * {@code MetricSetService} to {@code TestSuiteService} cycle (the suite service attaches sets, the set services
 * need to look at, lock and refresh suites).
 *
 * <p>Invariant: MUST NOT grow service dependencies, or the DI graph stops being a DAG.
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricSetSuiteProvider {

    private final TestSuiteRepository testSuiteRepository;
    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;
    private final SuiteScoreWarningsRefresher suiteScoreWarningsRefresher;

    /** The full suite, or {@link EntityNotFoundException} (HTTP 404). */
    public TestSuite getSuite(UUID suiteId) {
        return testSuiteRepository
                .findById(suiteId)
                .orElseThrow(() -> new EntityNotFoundException("Test suite not found with id: " + suiteId));
    }

    /** Locks the suite row (after any set rows, per the lock order); 404 when the suite does not exist. */
    public void lockSuite(UUID suiteId) {
        if (!testSuiteRepository.lockById(suiteId)) {
            throw new EntityNotFoundException("Test suite not found with id: " + suiteId);
        }
    }

    /**
     * Re-evaluates the suite's score-reference warnings against the metric names of all its attached sets. Call
     * inside a meta transaction after the suite's metrics or attachments changed.
     */
    public void refreshScoreWarnings(UUID suiteId) {
        final TestSuite suite = getSuite(suiteId);
        suiteScoreWarningsRefresher.refresh(suite, metricDefinitionRepository.findNamesByTestSuiteId(suiteId));
    }
}
