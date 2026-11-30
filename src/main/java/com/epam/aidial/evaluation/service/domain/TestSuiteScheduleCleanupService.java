package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.client.scheduler.DialSchedulerClient;
import com.epam.aidial.evaluation.data.db.model.TestSuiteSchedule;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteScheduleRepository;
import com.epam.aidial.evaluation.runner.client.dialcore.DialCoreClientException;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Removes schedules from the DIAL Core scheduler together with their mapping rows. Kept separate from
 * {@link TestSuiteScheduleService} so that {@link TestSuiteService} can clean up on suite deletion without a
 * dependency cycle (the schedule service depends on the suite service).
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
     * Deletes the schedule in the scheduler (already gone is fine), then its mapping row. A scheduler failure other
     * than "not found" is rethrown and the mapping row is kept, so the schedule stays manageable.
     */
    public void deleteSchedule(String scheduleId) {
        try {
            schedulerClient.delete(scheduleId);
        } catch (DialCoreClientException e) {
            if (!isNotFound(e)) {
                throw e;
            }
            log.info("Schedule {} was already absent from the scheduler: {}", scheduleId, e.getMessage(), e);
        }
        repository.deleteById(scheduleId);
    }

    /**
     * Best-effort removal of every schedule of the suite, so that deleting a suite never depends on the scheduler (a
     * schedule can be removed only by its owner, and the scheduler may be unavailable). The mapping row is removed only
     * after the scheduler confirmed the delete. Any scheduler error, including 404, keeps the row and is logged at
     * WARN: the scheduler answers 404 both for an absent schedule and for one the caller does not own, so a 404 cannot
     * be taken as "already gone" here. The kept row identifies a schedule whose suite is gone, so it can be cleaned up
     * later with a suitable credential. Until then the schedule keeps firing into a 404.
     */
    public void deleteAllForSuite(UUID suiteId) {
        for (TestSuiteSchedule link : repository.findAllByTestSuiteId(suiteId)) {
            try {
                schedulerClient.delete(link.getScheduleId());
                repository.deleteById(link.getScheduleId());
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

    private static boolean isNotFound(DialCoreClientException e) {
        return e.getStatusCode().value() == HttpStatus.NOT_FOUND.value();
    }
}
