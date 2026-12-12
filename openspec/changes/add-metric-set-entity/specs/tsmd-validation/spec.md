## ADDED Requirements

### Requirement: Metric validation per attached suite
Suite-independent validation (declaration/version consistency, `condition` syntax, binding shape, name rules) SHALL be stored with the metric definition. Context validation of bindings against the dataset schema and the suite's response-column union (request #0 plus the request chain; owned by the suite, or by its bound Request Config once that entity exists) SHALL be evaluated per suite the set is attached to, and its result SHALL be reported on the metric for that suite (response `valid`/`validationWarnings`) without affecting the suite's own `valid` flag or warnings, which stay configuration-only as before. A metric SHALL be considered runnable for a suite only when its set-level validation passes, it is enabled, and its context validation for that suite passes. The same metric MAY therefore be valid for one suite and invalid for another.
Status: **Planned**

#### Scenario: Same metric, two suites
- **WHEN** a shared metric binds response column `answer` and suite A declares that response column while suite B does not
- **THEN** the metric SHALL run for A and be reported unresolved for B

#### Scenario: Disabled metric
- **WHEN** a metric is disabled in its set
- **THEN** it SHALL not run for any attached suite

### Requirement: Cross-set metric name uniqueness
Metric names SHALL be unique case-insensitively across all sets attached to one suite. The check SHALL run on attach, on create/update/rename of a metric in a PRIVATE set (a PUBLIC set shared by many suites is not checked on write; clients SHOULD consult the set's dependents listing before editing it), and on clone. The check takes no locks and is best-effort: a violation SHALL return HTTP 409 `METRIC_NAME_COLLISION` naming the metric and sets, while a duplicate left by concurrent writers SHALL be flagged invalid on the suite-scoped metric reads and SHALL make run creation fail with HTTP 409 `INVALID_OPERATION`.
Status: **Planned**

#### Scenario: Collision on attach
- **WHEN** a suite already has a `Faithfulness` metric and a set with another `Faithfulness` is attached
- **THEN** the system SHALL respond with HTTP 409 `METRIC_NAME_COLLISION`

#### Scenario: Collision case-insensitive
- **WHEN** names differ only by case
- **THEN** they SHALL collide
