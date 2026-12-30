package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Concurrency control on a test suite row, owned by the suite domain: the row lock and the {@code version} bump other
 * domains need when they change something that is part of the suite but stored elsewhere (its attached Metric Sets).
 * Like {@link SuiteScoreWarningsRefresher} it is the suite domain's narrow write surface for them, so they never write
 * the suite through its repository and never depend on {@code TestSuiteService} (which would form a cycle).
 *
 * <p>Must be called inside a meta transaction: the lock is held, and the bump is part of, the caller's transaction.
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class TestSuiteConcurrencyControl {

    private final TestSuiteRepository testSuiteRepository;
    private final TransactionTimestampContext transactionTimestampContext;

    /**
     * Locks the suite row ({@code SELECT ... FOR UPDATE}) until the caller's transaction ends.
     *
     * @throws EntityNotFoundException the suite does not exist (HTTP 404)
     */
    public void lock(UUID suiteId) {
        if (!testSuiteRepository.lockById(suiteId)) {
            throw new EntityNotFoundException("Test suite not found with id: " + suiteId);
        }
    }

    /**
     * Bumps the suite's {@code version} (and {@code updated_at_ms}). With {@code expectedVersion} the write is guarded
     * by it; without it the bump is unconditional.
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
}
