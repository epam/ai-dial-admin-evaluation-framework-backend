package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The Metric Set services' narrow window onto test suites. Like {@link DatasetSchemaProvider} it depends only on
 * repositories and the stateless score-warning refresher, never on {@code TestSuiteService}, which breaks the
 * {@code MetricSetService} to {@code TestSuiteService} cycle (the suite service attaches sets, the set services
 * need to look at and refresh suites).
 *
 * <p>The only suite columns written through here are the score-reference warnings (derived from the attached sets'
 * metric names) and {@code version} (the attached sets are part of the suite's representation). Everything else
 * about a suite is owned by {@code TestSuiteService}.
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
    private final TransactionTimestampContext transactionTimestampContext;

    /** The full suite, or {@link EntityNotFoundException} (HTTP 404). */
    public TestSuite getSuite(UUID suiteId) {
        return testSuiteRepository.findById(suiteId).orElseThrow(() -> suiteNotFound(suiteId));
    }

    /**
     * Locks the suite row ({@code SELECT ... FOR UPDATE}) until the caller's transaction ends. Serializes creating
     * the suite's private set; the private-set trigger takes the same lock when a PRIVATE set is attached, so the
     * lock order (suite row, then a newly created set row) cannot invert.
     *
     * @throws EntityNotFoundException the suite does not exist (HTTP 404)
     */
    public void lockSuite(UUID suiteId) {
        if (!testSuiteRepository.lockById(suiteId)) {
            throw suiteNotFound(suiteId);
        }
    }

    /**
     * Bumps the suite's {@code version} after an explicit change of its attached Metric Sets, so its {@code ETag}
     * changes with its {@code metricSetIds}. With {@code expectedVersion} (a client's {@code If-Match}) the write is
     * guarded by it.
     *
     * @return the suite's new version
     * @throws VersionConflictException {@code expectedVersion} does not match (HTTP 409)
     */
    public long bumpVersion(UUID suiteId, Long expectedVersion) {
        try {
            return testSuiteRepository.bumpVersion(
                    suiteId, expectedVersion, transactionTimestampContext.getTimestamp());
        } catch (OptimisticLockException ex) {
            throw new VersionConflictException(ex.getMessage(), suiteId, expectedVersion);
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

    private static EntityNotFoundException suiteNotFound(UUID suiteId) {
        return new EntityNotFoundException("Test suite not found with id: " + suiteId);
    }
}
