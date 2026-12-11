## ADDED Requirements

### Requirement: Suite metric set attachment and score resolution
A suite SHALL expose `metricSetIds` in `TestSuiteResponseDto` (attached set ids, possibly empty). `metric::<name>::<field>` references in `overallScore` and `testCaseOverallScore` SHALL resolve against the union of metric names of the attached sets; unresolved references SHALL remain `UNRESOLVED_REFERENCE` warnings that make the suite invalid. A run SHALL execute the enabled and valid metrics of all attached sets. Deleting a suite SHALL remove its link rows and its PRIVATE sets in the same transaction and SHALL leave PUBLIC sets untouched. Attachment is managed through `PUT /api/v1/test-suites/{id}/metric-sets` (see `metric-sets`).
Status: **Planned**

#### Scenario: Score resolves across sets
- **WHEN** a suite's overall score references metrics defined in two different attached sets
- **THEN** both references SHALL resolve and the suite SHALL have no unresolved-reference warning

#### Scenario: Detached set leaves dangling reference
- **WHEN** a set containing a referenced metric is detached from the suite
- **THEN** the suite SHALL carry an `UNRESOLVED_REFERENCE` warning

#### Scenario: Delete suite
- **WHEN** a suite with one PRIVATE and one PUBLIC attached set is deleted
- **THEN** the PRIVATE set and its metrics SHALL be deleted and the PUBLIC set SHALL remain

#### Scenario: Run executes metrics from all sets
- **WHEN** a run is created on a suite with two attached sets
- **THEN** the computation SHALL include the enabled and valid metrics of both sets
