-- Link between a test suite and a schedule that lives in the DIAL Core scheduler application.
-- The scheduler's list response does not carry the target URL and cannot be filtered by suite, so EF
-- keeps only this mapping (schedule_id -> test_suite_id) plus audit columns; cron, run configuration,
-- state and history stay in the scheduler.
-- There is deliberately no foreign key to test_suites: deleting a suite removes its schedules from the scheduler
-- (best effort) and then only the mapping rows of the removed schedules. A row whose schedule could not be removed
-- (for example the caller is not the owner) stays behind with its suite gone, so a later cleanup can find it by
-- matching test_suite_id against test_suites and delete the schedule.
CREATE TABLE test_suite_schedules (
    schedule_id    VARCHAR(255) NOT NULL PRIMARY KEY,
    test_suite_id  VARCHAR(36)  NOT NULL,
    created_by     VARCHAR(255) NOT NULL,
    created_at     BIGINT       NOT NULL
);

CREATE INDEX idx_test_suite_schedules_suite
    ON test_suite_schedules (test_suite_id, created_at DESC);
