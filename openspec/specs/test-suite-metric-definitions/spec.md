# Test Suite Metric Definitions

## Purpose
This spec describes CRUD management of metric definitions within a test suite. A Test Suite Metric Definition (TSMD) materializes the selection and configuration of a metric declaration within a specific test suite, including parameter bindings that map metric input/config properties to test case columns, response columns, or constant values.

Status: **Implemented**

## Requirements

### Requirement: Create a Test Suite Metric Definition
The system SHALL allow creating a TSMD within a test suite via `POST /api/v1/test-suites/{suiteId}/metric-definitions`. The request body SHALL include `name` (required, max 255 characters), `metricDeclarationId` (required, UUID referencing an existing metric declaration), `metricDeclarationVersionId` (required, UUID referencing an existing version belonging to the given metric declaration), `configBindings` (optional, defaults to `[]`), `inputBindings` (optional, defaults to `[]`), and `enabled` (optional boolean, defaults to `true`). The system SHALL validate that `metricDeclarationVersionId` belongs to the referenced `metricDeclarationId`; if the version does not exist or does not belong to the declaration, the system SHALL respond with HTTP 404. The system SHALL hard-validate that `configBindings` and `inputBindings` contain no duplicate `property` values within each list (HTTP 400 on violation). After persisting, the system SHALL compute and store a soft-validation result (`is_valid`, `validation_warnings`). The response SHALL return the created TSMD with all fields including `enabled`, `valid`, and `validationWarnings`.

#### Scenario: Successful creation
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with a valid body containing `name`, `metricDeclarationId`, and `metricDeclarationVersionId`
- **THEN** system SHALL create the TSMD using the client-supplied `metricDeclarationVersionId`, set `createdAt` and `updatedAt` to current epoch ms, compute `is_valid` / `validation_warnings`, and respond with HTTP 201 and the created TSMD including `enabled`, `valid`, `validationWarnings`

#### Scenario: Creation with bindings
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with `configBindings` and `inputBindings` containing valid binding entries
- **THEN** system SHALL persist the bindings as JSONB and return them in the response

#### Scenario: Default enabled on creation
- **WHEN** client creates a TSMD without specifying `enabled`
- **THEN** the response SHALL include `enabled = true`

#### Scenario: Test suite not found
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with a non-existent `suiteId`
- **THEN** system SHALL respond with HTTP 404

#### Scenario: Metric declaration version not found or mismatch
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with a `metricDeclarationVersionId` that does not exist or does not belong to the referenced `metricDeclarationId`
- **THEN** system SHALL respond with HTTP 404

#### Scenario: Duplicate name within suite
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with a `name` that already exists (case-insensitive) in the same test suite
- **THEN** system SHALL respond with HTTP 409 and error code `UNIQUE_CONSTRAINT_VIOLATION`

#### Scenario: Missing required fields
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` without `name`, without `metricDeclarationId`, or without `metricDeclarationVersionId`
- **THEN** system SHALL respond with HTTP 400 and error code `VALIDATION_ERROR`

#### Scenario: Duplicate property in bindings rejected
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with `configBindings` or `inputBindings` containing two entries with the same `property` value
- **THEN** system SHALL respond with HTTP 400 and error code `VALIDATION_ERROR`

### Requirement: Get a Test Suite Metric Definition by ID
The system SHALL allow retrieving a single TSMD via `GET /api/v1/test-suites/{suiteId}/metric-definitions/{id}`.

#### Scenario: Successful retrieval
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions/{id}` for an existing TSMD belonging to that suite
- **THEN** system SHALL respond with HTTP 200 and the full TSMD including `id`, `testSuiteId`, `metricDeclarationId`, `metricDeclarationVersionId`, `name`, `configBindings`, `inputBindings`, `enabled`, `valid`, `validationWarnings`, `createdAt`, `updatedAt`

#### Scenario: TSMD not found
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a non-existent `id`
- **THEN** system SHALL respond with HTTP 404

#### Scenario: TSMD belongs to different suite
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions/{id}` where the TSMD exists but belongs to a different suite
- **THEN** system SHALL respond with HTTP 404

### Requirement: List Test Suite Metric Definitions
The system SHALL allow listing TSMDs for a test suite via `GET /api/v1/test-suites/{suiteId}/metric-definitions` with pagination, filtering, and sorting.

#### Scenario: Paginated list
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?page=0&size=50`
- **THEN** system SHALL return a paginated response with TSMDs belonging to that suite

#### Scenario: Filter by name
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?filter=name:contains:accuracy`
- **THEN** system SHALL return only TSMDs whose name matches the filter

#### Scenario: Filter by metric declaration name (exact match)
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?filter=metricDeclarationName:eq:Accuracy`
- **THEN** system SHALL return only TSMDs whose underlying metric declaration name equals "Accuracy"

#### Scenario: Filter by metric declaration name (substring)
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?filter=metricDeclarationName:contains:accur`
- **THEN** system SHALL return only TSMDs whose underlying metric declaration name contains the substring (case-insensitive)

#### Scenario: Filter by metric declaration name (not equal)
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?filter=metricDeclarationName:ne:Latency`
- **THEN** system SHALL return only TSMDs whose underlying metric declaration name is not "Latency"

#### Scenario: Sort by name
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?sort=name,asc`
- **THEN** system SHALL return TSMDs sorted by name ascending

#### Scenario: Sort by createdAt
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?sort=createdAt,desc`
- **THEN** system SHALL return TSMDs sorted by creation timestamp descending

#### Scenario: Default sort order
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions` without sort parameter
- **THEN** system SHALL return results sorted by `createdAt,desc`

#### Scenario: Invalid filter field
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions?filter=unknownField:eq:value`
- **THEN** system SHALL respond with HTTP 400

#### Scenario: Empty list
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions` and the suite has no TSMDs
- **THEN** system SHALL respond with HTTP 200 and an empty page result

#### Scenario: List response items include validation state fields
- **WHEN** client calls `GET /api/v1/test-suites/{suiteId}/metric-definitions`
- **THEN** each item in the response SHALL include `enabled`, `valid`, and `validationWarnings` alongside all other TSMD response fields

### Requirement: Update a Test Suite Metric Definition
The system SHALL allow updating a TSMD via `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}`. The update body SHALL include `name`, `metricDeclarationId`, `metricDeclarationVersionId`, `configBindings`, `inputBindings`, and `enabled`. The system SHALL validate that `metricDeclarationVersionId` belongs to the referenced `metricDeclarationId`; if the version does not exist or does not belong to the declaration, the system SHALL respond with HTTP 404. The system SHALL hard-validate no duplicate `property` values within each binding list (HTTP 400 on violation). After persisting, the system SHALL recompute the soft-validation result and store the new `is_valid` / `validation_warnings`. The system SHALL use the client-supplied `metricDeclarationVersionId` without auto-resolving to latest.

#### Scenario: Successful update
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a valid body containing `metricDeclarationId` and `metricDeclarationVersionId`
- **THEN** system SHALL update the TSMD, recompute validation state, update `updatedAt`, and respond with HTTP 200 and the updated TSMD including `enabled`, `valid`, `validationWarnings`

#### Scenario: Update name to duplicate
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a `name` that already belongs to a different TSMD in the same suite (case-insensitive)
- **THEN** system SHALL respond with HTTP 409 and error code `UNIQUE_CONSTRAINT_VIOLATION`

#### Scenario: TSMD not found on update
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a non-existent `id`
- **THEN** system SHALL respond with HTTP 404

#### Scenario: Change metric declaration and version reference
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a different `metricDeclarationId` and corresponding `metricDeclarationVersionId`
- **THEN** system SHALL update both references using the client-supplied values and recompute validation state

#### Scenario: Toggle enabled flag
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with `enabled = false`
- **THEN** system SHALL set `is_enabled = false` and return `enabled = false` in the response

#### Scenario: Metric declaration version not found or mismatch on update
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a `metricDeclarationVersionId` that does not exist or does not belong to the referenced `metricDeclarationId`
- **THEN** system SHALL respond with HTTP 404

### Requirement: TSMD name MUST NOT contain `::` (double colon)
The service SHALL reject Test Suite Metric Definition create and update requests in which `name` contains the `::` (double-colon) sequence. The `::` sequence is reserved as the column-family separator in the evaluation summary CSV export; a single colon `:` is permitted in the name. Validation applies uniformly to `POST /api/v1/test-suites/{suiteId}/metric-definitions` and `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}`. Pre-existing rows with `::`-bearing names are NOT migrated; any subsequent update of such a TSMD SHALL fail validation until the name is changed.

#### Scenario: Create rejected when TSMD name contains a double colon
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with `name = "Acc::uracy"`
- **THEN** system SHALL respond with HTTP 400, error code `VALIDATION_ERROR`, and a field-bound message identifying the `name` field

#### Scenario: Update rejected when TSMD name contains a double colon
- **WHEN** client calls `PUT /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with `name = "Acc::uracy"`
- **THEN** system SHALL respond with HTTP 400, error code `VALIDATION_ERROR`, and a field-bound message identifying the `name` field

#### Scenario: Create accepted when TSMD name contains a single colon
- **WHEN** client calls `POST /api/v1/test-suites/{suiteId}/metric-definitions` with a `name` containing a single colon `:` but no `::` sequence (e.g. `"Acc:uracy"`)
- **THEN** system SHALL persist the TSMD and respond with HTTP 201

### Requirement: Delete a Test Suite Metric Definition
The system SHALL allow deleting a TSMD via `DELETE /api/v1/test-suites/{suiteId}/metric-definitions/{id}`.

#### Scenario: Successful deletion
- **WHEN** client calls `DELETE /api/v1/test-suites/{suiteId}/metric-definitions/{id}` for an existing TSMD
- **THEN** system SHALL delete the TSMD and respond with HTTP 204

#### Scenario: TSMD not found on delete
- **WHEN** client calls `DELETE /api/v1/test-suites/{suiteId}/metric-definitions/{id}` with a non-existent `id`
- **THEN** system SHALL respond with HTTP 404

#### Scenario: Cascade delete with test suite
- **WHEN** a test suite is deleted
- **THEN** system SHALL automatically delete all TSMDs belonging to that suite via CASCADE

### Requirement: Parameter binding model
Each TSMD SHALL store `configBindings` and `inputBindings` as JSONB arrays. Each binding entry SHALL have a `property` field (String, the flat top-level key in the metric's config or input schema) and a `source` object with a `$type` discriminator. The system SHALL support three source types:
- `TestCase`: with `columnName` (String) referencing a column from the test suite's `testCaseSchema`
- `Response`: with `columnName` (String) referencing a column from the test suite's `responseColumns`
- `Constant`: with `value` (any JSON value — string, number, boolean, object, array, or `null`). A `null` value is accepted as stored state; soft validation determines whether it is valid based on the target property's required status in the metric schema.

#### Scenario: TestCase binding source
- **WHEN** a TSMD is created with a binding `{"property": "reference", "source": {"$type": "TestCase", "columnName": "expected_output"}}`
- **THEN** system SHALL persist and return the binding with the `TestCase` source type

#### Scenario: Response binding source
- **WHEN** a TSMD is created with a binding `{"property": "actual", "source": {"$type": "Response", "columnName": "model_answer"}}`
- **THEN** system SHALL persist and return the binding with the `Response` source type

#### Scenario: Constant binding source
- **WHEN** a TSMD is created with a binding `{"property": "threshold", "source": {"$type": "Constant", "value": 0.8}}`
- **THEN** system SHALL persist and return the binding with the `Constant` source type

#### Scenario: Constant with complex JSON value
- **WHEN** a TSMD is created with a binding `{"property": "options", "source": {"$type": "Constant", "value": {"key": "val"}}}`
- **THEN** system SHALL persist and return the binding with the object value intact

#### Scenario: Constant with null value accepted
- **WHEN** a TSMD is created with a binding `{"property": "model", "source": {"$type": "Constant", "value": null}}`
- **THEN** system SHALL accept the request (HTTP 201) and persist the null constant value

### Requirement: condition field on a Test Suite Metric Definition
A Test Suite Metric Definition SHALL carry an optional `condition` string (max 2000 chars), persisted in a new nullable `test_suite_metric_definitions.condition VARCHAR(2000)` column and exposed on the request and response DTOs. Null/blank means the metric always runs. Runtime semantics are specified in the `conditional-metric-execution` spec; write-time syntax validation is specified in `tsmd-validation`.

#### Scenario: Condition round-trips through the API
- **WHEN** a metric definition is created with a `condition` and read back
- **THEN** the response includes the same `condition` string; single-turn/unconditional definitions omit or return null

### Requirement: Metric definitions are owned by a Metric Set
A test suite metric definition SHALL belong to exactly one Metric Set (`metric_set_id`); a suite no longer owns metric definitions directly. A suite's effective metrics are the union of the metric definitions of its attached Metric Sets. Name uniqueness is per set (case-insensitive) and, across a suite's attached sets, enforced by the cross-set collision rule. Any earlier statement that a metric definition belongs to a suite through `test_suite_id` is superseded.
Status: **Implemented**

#### Scenario: Effective metrics are the union
- **WHEN** a suite has two attached sets with three and two metrics
- **THEN** the suite's effective metrics SHALL be those five

### Requirement: Compatibility alias for suite metric definition endpoints
`/api/v1/test-suites/{suiteId}/metric-definitions` (including `/aggregated`) SHALL remain with its existing request contract. Reads SHALL return the union of the attached sets' metric definitions, each carrying `metricSetId`. Create SHALL append the metric to the suite's private set (a suite has at most one); when the suite has no private set the system SHALL first create one silently (named `METRIC_SET_<metric set id>`) and attach it. Create SHALL apply the cross-set name-collision rule and SHALL create nothing when it fails, all in one transaction; the client SHALL NOT need to supply a set. Update and delete SHALL work on any metric in the union, including a metric of an attached PUBLIC set, in which case the system SHALL apply the same guards, version bump and dependents revalidation as the set-scoped endpoints. Deleting the last metric of a PRIVATE set SHALL delete that set. A metric id not in the union SHALL return HTTP 404 `NOT_FOUND`.
Status: **Implemented**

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

### Requirement: TSMD response DTO shape
The TSMD response SHALL include: `id` (UUID), `metricSetId` (UUID, the owning Metric Set), `testSuiteId` (UUID, present on suite-scoped reads and absent on Metric Set-scoped reads), `metricDeclarationId` (UUID), `metricDeclarationVersionId` (UUID), `name` (String), `metricDeclarationName` (String — the human-readable name of the referenced metric declaration), `configBindings` (list of binding objects), `inputBindings` (list of binding objects), `enabled` (boolean), `valid` (boolean — on suite-scoped reads the metric's validity in that suite's context, see `tsmd-validation`), `validationWarnings` (list of `ValidationWarningDto`, always present, empty array when valid), `createdAt` (epoch ms), `updatedAt` (epoch ms). The `configBindings` and `inputBindings` fields SHALL be serialized as JSON arrays (not as raw JSON strings).

#### Scenario: Response includes all fields
- **WHEN** client retrieves a TSMD via GET
- **THEN** the response body SHALL contain all specified fields with correct types, including `metricDeclarationName`, `enabled`, `valid`, and `validationWarnings`

#### Scenario: validationWarnings is empty array when TSMD is valid
- **WHEN** client retrieves a TSMD that has no validation warnings
- **THEN** `validationWarnings` SHALL be `[]` (not null)

#### Scenario: metricDeclarationName populated on create
- **WHEN** client creates a TSMD via POST
- **THEN** the response body SHALL include `metricDeclarationName` with the name of the referenced metric declaration

#### Scenario: metricDeclarationName populated on update
- **WHEN** client updates a TSMD via PUT (potentially changing the metric declaration reference)
- **THEN** the response body SHALL include `metricDeclarationName` reflecting the current metric declaration

### Requirement: OpenAPI documentation
The controller SHALL include OpenAPI annotations (`@Tag`, `@Operation`, `@ApiResponse`, `@Schema`) for all endpoints. Filter and sort query parameters SHALL be documented via `OpenApiQueryParamCustomizer` registration.

#### Scenario: Swagger UI shows TSMD endpoints
- **WHEN** developer opens Swagger UI
- **THEN** all TSMD CRUD endpoints SHALL be listed with descriptions, request/response schemas, and query parameter documentation

### Requirement: Metric definition mutations refresh suite score-reference warnings
After a successful TSMD create, update or delete, the system SHALL recompute the score-reference warnings of every suite the metric's Metric Set is attached to, using the union of that suite's attached sets, (see `test-suites` "Score metric reference validation") synchronously, in the same transaction, before responding. Only score-reference warnings (those whose `path` starts with `$.overallScore.` or `$.testCaseOverallScore.`) SHALL be replaced; all other suite warnings SHALL be kept unchanged. The suite's `isValid` SHALL then equal "warnings list is empty". The rest of the suite configuration SHALL NOT be revalidated. When the resulting warnings and validity are unchanged, the suite SHALL NOT be written (its `updatedAt` stays the same). Unreadable stored score content SHALL NOT fail the TSMD mutation (an unreadable `overallScore` yields an `UNSUPPORTED_SCORE_FUNCTION` warning; an unreadable `testCaseOverallScore` is ignored); other refresh failures SHALL roll back the TSMD mutation.

Status: **Implemented**

#### Scenario: Creating the referenced metric resolves the warning
- **WHEN** a suite carries an `UNRESOLVED_REFERENCE` warning for `Accuracy` and no other warnings, and client creates a TSMD named `Accuracy`
- **THEN** a subsequent `GET /api/v1/test-suites/{suiteId}` SHALL return `valid = true` with no warnings

#### Scenario: Deleting a referenced metric adds a warning
- **WHEN** client deletes the TSMD named `Accuracy` that the suite's `overallScore` references
- **THEN** the suite SHALL carry an `UNRESOLVED_REFERENCE` warning for `Accuracy` and `valid = false`

#### Scenario: Renaming a referenced metric adds a warning
- **WHEN** client updates the TSMD `Accuracy` to name `Precision` while the suite's score still references `Accuracy`
- **THEN** the suite SHALL carry an `UNRESOLVED_REFERENCE` warning for `Accuracy`

#### Scenario: Unrelated suite warnings are preserved
- **WHEN** a suite carries a binding warning and a score-reference warning, and a TSMD mutation resolves the score reference
- **THEN** the suite SHALL still carry the binding warning and remain `valid = false`

#### Scenario: Shared mutation refreshes every dependent suite
- **WHEN** a metric in a PUBLIC set attached to several suites is renamed (allowed because no score references it)
- **THEN** the score warnings of every attached suite SHALL be recomputed

#### Scenario: Unaffected mutation does not touch the suite
- **WHEN** client creates a TSMD not referenced by the suite's score definitions and the suite's score warnings do not change
- **THEN** the suite's `updatedAt` SHALL remain unchanged

## Implementation notes

- Ownership and attachment: `TestSuiteMetricDefinition.metricSetId`, `MetricSet`, `MetricSetRepository`; the suite endpoints are the alias implemented by `TestSuiteMetricDefinitionService` over the set-scoped `MetricSetMetricDefinitionService` (see the `metric-sets` spec and `docs/patterns/metric-sets.md`).
- The first inline add creates the private set via `MetricSetService.findOrCreatePrivateSet`; deleting the last metric of a private set calls `MetricSetService.deletePrivateSetIfEmpty`.

- `TestSuiteMetricDefinitionService` create/update/delete → `SuiteScoreWarningsRefresher` → `ScoreReferenceValidator`, persisted via `TestSuiteRepository.updateValidation`.
