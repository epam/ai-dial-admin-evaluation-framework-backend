-- Introduce the Metric Set entity
--
-- See openspec/changes/add-metric-set-entity/{proposal,design,tasks}.md.
--
-- A Metric Set is a named, shareable group of test suite metric definitions (TSMDs). TSMDs are
-- owned by a set (test_suite_metric_definitions.metric_set_id) instead of by a suite, and a suite
-- attaches zero, one or many sets through the test_suite_metric_sets link table.
--
-- Backfill: every suite that has at least one TSMD gets exactly one PRIVATE set grouping its
-- existing metrics. The set reuses the suite's id as its own id (separate table, so no clash), which
-- makes the backfill a pure column copy and keeps it deterministic and idempotent-looking for
-- operators; the set is named 'METRIC_SET_' || id like the sets the application creates later.
--
-- Cross-set metric-name uniqueness per suite cannot be a DB constraint; it is enforced in the
-- application (MetricNameCollisionChecker). Within one set the unique index below is real.


------------------------------------------------------------------------------
-- 1. metric_sets
------------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS metric_sets (
    id            VARCHAR(36)  PRIMARY KEY,
    name          VARCHAR(255) NOT NULL,
    description   VARCHAR(2000),
    visibility    VARCHAR(16)  NOT NULL
                               CONSTRAINT ck_metric_sets_visibility
                               CHECK (visibility IN ('PUBLIC', 'PRIVATE')),
    version       BIGINT       NOT NULL DEFAULT 0,
    created_by    VARCHAR(255) NOT NULL,
    created_at_ms BIGINT       NOT NULL,
    updated_at_ms BIGINT       NOT NULL
);

-- Case-insensitive name uniqueness among PUBLIC sets only; PRIVATE sets may share names.
CREATE UNIQUE INDEX IF NOT EXISTS uq_metric_sets_public_name
    ON metric_sets (LOWER(name))
    WHERE visibility = 'PUBLIC';

CREATE INDEX IF NOT EXISTS idx_metric_sets_created_at_ms ON metric_sets (created_at_ms DESC);


------------------------------------------------------------------------------
-- 2. test_suite_metric_sets (many-to-many link)
------------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS test_suite_metric_sets (
    test_suite_id VARCHAR(36) NOT NULL,
    metric_set_id VARCHAR(36) NOT NULL,
    attached_at   BIGINT      NOT NULL,
    CONSTRAINT pk_test_suite_metric_sets PRIMARY KEY (test_suite_id, metric_set_id),
    CONSTRAINT fk_tsms_test_suite
        FOREIGN KEY (test_suite_id) REFERENCES test_suites (id) ON DELETE CASCADE,
    CONSTRAINT fk_tsms_metric_set
        FOREIGN KEY (metric_set_id) REFERENCES metric_sets (id) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_tsms_metric_set_id ON test_suite_metric_sets (metric_set_id);


------------------------------------------------------------------------------
-- 3. PRIVATE Metric Set attachment guard
--
-- Two rules, both for a PRIVATE set being linked:
--   (1) it is not already linked to a different suite     -> PRIVATE_METRIC_SET_ALREADY_ATTACHED
--   (2) the suite has no other attached PRIVATE set       -> SUITE_ALREADY_HAS_PRIVATE_METRIC_SET
-- Lock order: metric_sets row first, then the test_suites row (the same order the application
-- paths use). The suite-row lock serializes concurrent attaches of two different PRIVATE sets to
-- one suite. Errors are raised with ERRCODE 'P0001'; the global exception handler maps both
-- messages to HTTP 409.
------------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION fn_test_suite_metric_sets_private_guard()
    RETURNS TRIGGER AS $$
DECLARE
    target_visibility VARCHAR(16);
BEGIN
    SELECT visibility
    INTO   target_visibility
    FROM   metric_sets
    WHERE  id = NEW.metric_set_id
    FOR UPDATE;

    IF target_visibility IS NULL OR target_visibility <> 'PRIVATE' THEN
        -- Missing set: the FK rejects it. PUBLIC set: no restriction.
        RETURN NEW;
    END IF;

    IF EXISTS (SELECT 1
               FROM   test_suite_metric_sets
               WHERE  metric_set_id = NEW.metric_set_id
                 AND  test_suite_id <> NEW.test_suite_id) THEN
        RAISE EXCEPTION 'PRIVATE_METRIC_SET_ALREADY_ATTACHED'
            USING ERRCODE = 'P0001';
    END IF;

    PERFORM 1 FROM test_suites WHERE id = NEW.test_suite_id FOR UPDATE;

    IF EXISTS (SELECT 1
               FROM   test_suite_metric_sets l
                      JOIN metric_sets s ON s.id = l.metric_set_id
               WHERE  l.test_suite_id = NEW.test_suite_id
                 AND  l.metric_set_id <> NEW.metric_set_id
                 AND  s.visibility = 'PRIVATE') THEN
        RAISE EXCEPTION 'SUITE_ALREADY_HAS_PRIVATE_METRIC_SET'
            USING ERRCODE = 'P0001';
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS tg_test_suite_metric_sets_private_guard ON test_suite_metric_sets;

CREATE TRIGGER tg_test_suite_metric_sets_private_guard
    BEFORE INSERT ON test_suite_metric_sets
    FOR EACH ROW
    EXECUTE FUNCTION fn_test_suite_metric_sets_private_guard();


------------------------------------------------------------------------------
-- 4. Backfill: one PRIVATE set per suite that has TSMDs (set id = suite id), linked to the suite
------------------------------------------------------------------------------

INSERT INTO metric_sets (id, name, description, visibility, version, created_by, created_at_ms, updated_at_ms)
SELECT ts.id,
       'METRIC_SET_' || ts.id,
       NULL,
       'PRIVATE',
       0,
       ts.created_by,
       ts.created_at_ms,
       ts.updated_at_ms
FROM test_suites ts
WHERE EXISTS (SELECT 1 FROM test_suite_metric_definitions d WHERE d.test_suite_id = ts.id)
ON CONFLICT (id) DO NOTHING;

INSERT INTO test_suite_metric_sets (test_suite_id, metric_set_id, attached_at)
SELECT ts.id, ts.id, ts.created_at_ms
FROM test_suites ts
WHERE EXISTS (SELECT 1 FROM metric_sets s WHERE s.id = ts.id)
ON CONFLICT (test_suite_id, metric_set_id) DO NOTHING;


------------------------------------------------------------------------------
-- 5. test_suite_metric_definitions: ownership moves from the suite to the set
------------------------------------------------------------------------------

ALTER TABLE test_suite_metric_definitions
    ADD COLUMN IF NOT EXISTS metric_set_id VARCHAR(36);

UPDATE test_suite_metric_definitions
SET metric_set_id = test_suite_id
WHERE metric_set_id IS NULL;

ALTER TABLE test_suite_metric_definitions
    ALTER COLUMN metric_set_id SET NOT NULL;

ALTER TABLE test_suite_metric_definitions
    ADD CONSTRAINT fk_tsmd_metric_set
    FOREIGN KEY (metric_set_id) REFERENCES metric_sets (id) ON DELETE CASCADE;

DROP INDEX IF EXISTS uq_tsmd_suite_name;
DROP INDEX IF EXISTS idx_tsmd_test_suite_id;

-- Case-insensitive unique name within a set (cross-set uniqueness is application-enforced).
CREATE UNIQUE INDEX IF NOT EXISTS uq_tsmd_set_name
    ON test_suite_metric_definitions (metric_set_id, LOWER(name));

CREATE INDEX IF NOT EXISTS idx_tsmd_metric_set_id
    ON test_suite_metric_definitions (metric_set_id);


------------------------------------------------------------------------------
-- 6. Assert the backfill is complete before the old ownership column is dropped
------------------------------------------------------------------------------

DO $$
DECLARE
    orphan_tsmds     BIGINT;
    suites_with_tsmd BIGINT;
    linked_suites    BIGINT;
BEGIN
    SELECT COUNT(*) INTO orphan_tsmds
    FROM test_suite_metric_definitions d
    WHERE NOT EXISTS (SELECT 1 FROM metric_sets s WHERE s.id = d.metric_set_id);

    SELECT COUNT(DISTINCT test_suite_id) INTO suites_with_tsmd
    FROM test_suite_metric_definitions;

    SELECT COUNT(*) INTO linked_suites
    FROM test_suite_metric_sets l
    WHERE EXISTS (SELECT 1 FROM test_suite_metric_definitions d WHERE d.metric_set_id = l.metric_set_id);

    IF orphan_tsmds <> 0 THEN
        RAISE EXCEPTION 'add-metric-set-entity: % metric definition(s) have no metric set', orphan_tsmds;
    END IF;

    IF suites_with_tsmd <> linked_suites THEN
        RAISE EXCEPTION 'add-metric-set-entity: % suite(s) have metric definitions but % link row(s) were created',
            suites_with_tsmd, linked_suites;
    END IF;
END $$;

ALTER TABLE test_suite_metric_definitions
    DROP COLUMN test_suite_id;
