## ADDED Requirements

### Requirement: Metric definitions are owned by a Metric Set
A test suite metric definition SHALL belong to exactly one Metric Set (`metric_set_id`); a suite no longer owns metric definitions directly. A suite's effective metrics are the union of the metric definitions of its attached Metric Sets. Name uniqueness is per set (case-insensitive) and, across a suite's attached sets, enforced by the cross-set collision rule. Any earlier statement that a metric definition belongs to a suite through `test_suite_id` is superseded.
Status: **Planned**

#### Scenario: Effective metrics are the union
- **WHEN** a suite has two attached sets with three and two metrics
- **THEN** the suite's effective metrics SHALL be those five

### Requirement: Compatibility alias for suite metric definition endpoints
`/api/v1/test-suites/{suiteId}/metric-definitions` (including `/aggregated`) SHALL remain with its existing request contract. Reads SHALL return the union of the attached sets' metric definitions, each carrying `metricSetId`. Create SHALL append the metric to the suite's private set (a suite has at most one); when the suite has no private set the system SHALL first create one silently (named `METRIC_SET_<metric set id>`) and attach it. Create SHALL apply the cross-set name-collision rule and SHALL create nothing when it fails, all in one transaction; the client SHALL NOT need to supply a set. Update and delete SHALL work on any metric in the union, including a metric of an attached PUBLIC set, in which case the system SHALL apply the same guards, version bump and dependents revalidation as the set-scoped endpoints. Deleting the last metric of a PRIVATE set SHALL delete that set. A metric id not in the union SHALL return HTTP 404 `NOT_FOUND`.
Status: **Planned**

#### Scenario: First add to an empty suite creates the private set
- **WHEN** a client POSTs a metric definition to `/api/v1/test-suites/{suiteId}/metric-definitions` for a suite with no attached sets
- **THEN** the system SHALL create a PRIVATE Metric Set, attach it to the suite, store the metric with that set's id as `metricSetId`, and `metricSetIds` of the suite SHALL contain exactly that set

#### Scenario: Second add goes into the same private set
- **WHEN** a client adds another metric through the alias to a suite that already has the private set from an earlier add
- **THEN** the metric SHALL be stored in the same PRIVATE set and no new set SHALL be created

#### Scenario: Attaching a PUBLIC set after inline adds
- **WHEN** a client attaches a PUBLIC set through `PUT /api/v1/test-suites/{id}/metric-sets` on a suite with a private set
- **THEN** the suite SHALL have both sets attached and the metrics of both SHALL run

#### Scenario: Inline add after a PUBLIC set was attached
- **WHEN** a suite has only an attached PUBLIC set and a client adds a metric through the alias
- **THEN** the system SHALL create a PRIVATE set for the suite and store the metric there, leaving the PUBLIC set unchanged

#### Scenario: Name collision on add
- **WHEN** the new metric's name equals (ignoring case) a metric in any attached set
- **THEN** the system SHALL respond with HTTP 409 `METRIC_NAME_COLLISION` and no set and no metric SHALL be created

#### Scenario: Deleting the last metric removes the private set
- **WHEN** a client deletes the only metric of the suite's private set through the alias
- **THEN** the metric and its now-empty PRIVATE set SHALL both be gone and the next add SHALL create a fresh private set

#### Scenario: Private set was published
- **WHEN** the suite's private set has been published (now PUBLIC) and a client adds a metric through the alias
- **THEN** the system SHALL create a new PRIVATE set, store the metric there and leave the published set unchanged

#### Scenario: Read returns the union
- **WHEN** a client lists metric definitions of a suite with a PUBLIC set and a PRIVATE set
- **THEN** the response SHALL include metrics from both, each with its `metricSetId`

#### Scenario: Edit of a shared metric via the alias
- **WHEN** a client PUTs a metric that lives in an attached PUBLIC set through the alias
- **THEN** the metric SHALL be updated in the shared set, the set's `version` SHALL be bumped and every suite the set is attached to SHALL be revalidated

#### Scenario: Shared edit blocked by a guard
- **WHEN** an alias update or delete of a shared metric would break a dependent suite's score reference
- **THEN** the system SHALL respond with HTTP 409 `METRIC_SET_METRIC_IN_USE` and change nothing


### Requirement: Metric definition mutations refresh score warnings of all dependents
Mutations of metric definitions in any set SHALL refresh the overall-score reference warnings of every suite the set is attached to (not only a single owning suite), using `SuiteScoreWarningsRefresher` over the union of that suite's attached sets.
Status: **Planned**

#### Scenario: Shared mutation refreshes dependents
- **WHEN** a metric in a PUBLIC set is renamed (allowed because no score references it)
- **THEN** the score warnings of every attached suite SHALL be recomputed
