package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.client.scheduler.DialSchedulerClient;
import com.epam.aidial.evaluation.data.db.model.TestSuiteSchedule;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteScheduleRepository;
import com.epam.aidial.evaluation.runner.client.dialcore.DialCoreClientException;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Removes schedules from the DIAL Core scheduler together with their mapping rows. Kept separate from
 * {@link TestSuiteScheduleService} so that {@link TestSuiteService} can clean up on suite deletion without a
 * dependency cycle (the schedule service depends on the suite service).
 *
 * <p>A mapping row is removed only after the scheduler confirmed the delete. A scheduler 404 is never taken as
 * "already gone": the scheduler answers 404 both for an absent schedule and for one the caller does not own, so
 * treating it as success would drop the only record of a schedule that still exists.
 *
 * <p>Deliberately not transactional: every operation calls the scheduler, and a database transaction must not stay
 * open across HTTP calls.
 */
@Slf4j
@Service
@LogExecution
@RequiredArgsConstructor
public class TestSuiteScheduleCleanupService {

    private final DialSchedulerClient schedulerClient;
    private final TestSuiteScheduleRepository repository;

    /**
     * Deletes the schedule in the scheduler, then its mapping row. Any scheduler failure, including 404, is rethrown
     * and the mapping row is kept.
     */
    public void deleteSchedule(String scheduleId) {
        schedulerClient.delete(scheduleId);
        repository.deleteById(scheduleId);
    }

    /**
     * Best-effort removal of every schedule of the suite, so that deleting a suite never depends on the scheduler (a
     * schedule can be removed only by its owner, and the scheduler may be unavailable). A schedule the scheduler did
     * not confirm deleted keeps its mapping row and is logged at WARN. The kept row identifies a schedule whose suite
     * is gone, so it can be cleaned up later with a suitable credential. Until then the schedule keeps firing into a
     * 404.
     */
    public void deleteAllForSuite(UUID suiteId) {
        for (TestSuiteSchedule link : repository.findAllByTestSuiteId(suiteId)) {
            try {
                deleteSchedule(link.getScheduleId());
            } catch (DialCoreClientException e) {
                log.warn(
                        "Could not remove schedule {} of suite {} from the scheduler (not found, not owned by the"
                                + " caller, or unavailable); keeping its mapping row for a later cleanup, the"
                                + " schedule may keep firing into a 404 until then: {}",
                        link.getScheduleId(),
                        suiteId,
                        e.getMessage(),
                        e);
            }
        }
    }
}
