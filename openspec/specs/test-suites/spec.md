# Test Suites

## Purpose
This spec describes TestSuite authoring and management via the backend REST API.

Status: **Implemented**. Suites own execution configuration; `testCaseSchema` and test cases are managed under `Dataset` (see `datasets` and `test-cases`).

## Key Terms
- **TestSuite**: A named container for evaluation execution configuration. Has a `suiteType` discriminator (`DEPLOYMENT`, `ROUTE` or `MCP_TOOL`). ROUTE suites have `routesRef`, `endpointRef`, `requestTemplate` and `inputBindings`. DEPLOYMENT suites have `deploymentRef`, `endpointRef`, `requestTemplate`, and `inputBindings`. MCP_TOOL suites have `mcpDeploymentRef`, `toolRef`, `argumentTemplate`, and `inputBindings`. A suite may reference one `Dataset` via an optional `datasetId`; an unbound suite is editable but cannot run (the dataset owns `testCaseSchema` and the test-case rows). A suite narrows which of its dataset's test cases run through the optional `testCaseFilter` (see `suite-test-case-filter`); there is no per-suite exclude list.

## Requirements

### Requirement: List TestSuites (paginated)
The service SHALL provide a paginated endpoint to list TestSuites.
Status: **Implemented**

#### Scenario: Default pagination
- **WHEN** client calls `GET /api/v1/test-suites` without params
- **THEN** response SHALL be a page of TestSuites with default `page=0` and `size=20`

#### Scenario: Pagination bounds
- **WHEN** client calls `GET /api/v1/test-suites?page=<p>&size=<s>`
- **THEN** `page` SHALL be \(>= 0\) and `size` SHALL be between 1 and 100

#### Scenario: Sorting
- **WHEN** client calls `GET /api/v1/test-suites?sort=<field>[,<asc|desc>]` (repeatable)
- **THEN** system SHALL apply sorting using a whitelist of allowed fields

#### Scenario: Structured filtering (`filter`)
- **WHEN** client calls `GET /api/v1/test-suites?filter=<field>:<op>:<value>` (repeatable)
- **THEN** system SHALL apply AND-combined filters using a TestSuite-specific whitelist of fields and operators

#### Scenario: Filter by id (exact match)
- **WHEN** client calls `GET /api/v1/test-suites?filter=id:eq:<uuid>`
- **THEN** system SHALL return only the TestSuite with that exact id (or an empty page if not found)

#### Scenario: Filter by id (set membership)
- **WHEN** client calls `GET /api/v1/test-suites?filter=id:in:<uuid1>,<uuid2>`
- **THEN** system SHALL return only TestSuites whose id is in the provided comma-separated list

#### Scenario: Filter by description (substring, case-insensitive)
- **WHEN** client calls `GET /api/v1/test-suites?filter=description:co:evaluation`
- **THEN** system SHALL return only TestSuites whose `description` contains `"evaluation"` (case-insensitive)

#### Scenario: Filter by updatedAt range
- **WHEN** client calls `GET /api/v1/test-suites?filter=updatedAt:ge:1700000000000&filter=updatedAt:lt:1800000000000`
- **THEN** system SHALL return only TestSuites last updated within that epoch-millisecond range (AND semantics)

### Requirement: Suite references a dataset (optional `datasetId`)
A TestSuite SHALL reference at most one Dataset via an OPTIONAL `datasetId` field (UUID, NULLABLE FK in `test_suites.dataset_id` to `datasets.id`). The reference SHALL be optional on both create and update; suites with `datasetId = null` SHALL be persisted in an **unbound** state and SHALL be retrievable and editable, but SHALL NOT be runnable (see the "Trigger a test suite run" requirement in the `test-suite-runs` spec for the run-start guard). Many suites MAY share a single PUBLIC dataset; at most one suite MAY be bound to a given PRIVATE dataset at any time (enforced application-side and by the trigger defined in the `datasets` spec).
Status: **Implemented**

#### Scenario: Create without datasetId allowed (unbound suite)
- **WHEN** client calls `POST /api/v1/test-suites` with a body that omits `datasetId` or sends it as `null`
- **THEN** system SHALL create the suite with `datasetId = null`; the suite is in the unbound state and can be configured further; it cannot run until a `datasetId` is set

#### Scenario: Create with valid datasetId succeeds
- **WHEN** client calls `POST /api/v1/test-suites` with a `datasetId` referring to an existing dataset whose visibility allows the binding (PUBLIC always allows; PRIVATE allows iff it has zero current bindings — enforced by the trigger)
- **THEN** system SHALL create the suite with the given `datasetId`

#### Scenario: Create rejects unknown datasetId
- **WHEN** client calls `POST /api/v1/test-suites` with `datasetId` referring to a non-existent dataset
- **THEN** system SHALL respond with HTTP 404 (or HTTP 400 with `VALIDATION_ERROR` per project convention for FK pre-checks); the suite SHALL NOT be persisted

#### Scenario: Update can rebind PUBLIC-bound suite to a different dataset
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a `datasetId` differing from the current value, the new dataset exists, AND the current dataset's `visibility = PUBLIC` (or current `datasetId` is `null`)
- **THEN** system SHALL update the suite's `datasetId`, recalculate suite-level `isValid` and `validationWarnings` against the new dataset's schema, and return the updated entity

#### Scenario: Update rejects rebind/unbind when current dataset is PRIVATE
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a `datasetId` differing from the current value (including `null`), and the stored dataset's `visibility = PRIVATE`
- **THEN** system SHALL respond with HTTP 409 and error code `PRIVATE_DATASET_REBIND_FORBIDDEN` (see "Reject rebind/unbind when current dataset is PRIVATE" requirement)

#### Scenario: Update rejects unknown datasetId
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a `datasetId` referring to a non-existent dataset
- **THEN** system SHALL respond with HTTP 404 (or HTTP 400 per FK pre-check convention)

#### Scenario: Suite delete cascade is visibility-conditional
- **WHEN** client deletes a TestSuite via `DELETE /api/v1/test-suites/{id}`
- **THEN** if the suite is bound to a PRIVATE dataset, the dataset SHALL be cascade-deleted in the same transaction (see "Suite delete cascades a PRIVATE dataset" requirement); if the suite is bound to a PUBLIC dataset or is unbound, the dataset SHALL remain intact; in all cases the suite row and its owned meta children (TSMDs, runs, snapshots) SHALL be removed, and owned runs SHALL be tombstoned for analytics reads

#### Scenario: Dataset delete behavior depends on visibility
- **WHEN** client calls `DELETE /api/v1/datasets/{id}` without `force=true` and one or more `TestSuite` rows reference this dataset
- **THEN** if the dataset's `visibility = PUBLIC`, system SHALL respond with HTTP 409 (FK RESTRICT) — users must rebind or delete those suites first; if the dataset's `visibility = PRIVATE`, system SHALL atomically unbind the single bound suite (`dataset_id := NULL`) and delete the dataset (see the PRIVATE delete requirement in the `datasets` spec)

### Requirement: Reject rebind/unbind when current dataset is PRIVATE
When a TestSuite is currently bound to a `PRIVATE` dataset, `PUT /api/v1/test-suites/{id}` SHALL reject any request that changes `datasetId` — including setting it to a different dataset id OR to `null`. The rejection SHALL be HTTP 409 with error code `PRIVATE_DATASET_REBIND_FORBIDDEN`. The constraint exists because a PRIVATE dataset belongs exclusively to its one bound suite; unbinding it would orphan the dataset, and rebinding it elsewhere would violate the "one PRIVATE dataset, one suite" invariant. Users who want to swap the dataset of a PRIVATE-bound suite SHALL first delete the PRIVATE dataset (which unbinds the suite) and then PUT the suite with the new `datasetId`.
Status: **Implemented**

#### Scenario: Rebind PRIVATE-bound suite to different dataset rejected
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a `datasetId` differing from the stored value, and the stored dataset's `visibility = PRIVATE`
- **THEN** system SHALL respond with HTTP 409 and error code `PRIVATE_DATASET_REBIND_FORBIDDEN`; the suite's `datasetId` SHALL remain unchanged

#### Scenario: Unbind PRIVATE-bound suite (set to null) rejected
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with `datasetId: null` on a suite whose stored dataset's `visibility = PRIVATE`
- **THEN** system SHALL respond with HTTP 409 and error code `PRIVATE_DATASET_REBIND_FORBIDDEN`; the suite's `datasetId` SHALL remain unchanged

#### Scenario: Rebind PUBLIC-bound suite to different dataset succeeds
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a `datasetId` differing from the stored value, and the stored dataset's `visibility = PUBLIC`
- **THEN** system SHALL update `datasetId`, re-run suite-level validation against the new dataset's schema, and return the updated suite (the target must allow the binding: PUBLIC allows sharing, while a PRIVATE target already bound elsewhere is rejected; see "Concurrent PRIVATE-binding prevention" in `datasets`)

#### Scenario: Unbind PUBLIC-bound suite (set to null) succeeds
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with `datasetId: null` on a suite whose stored dataset's `visibility = PUBLIC`
- **THEN** system SHALL set `datasetId = null` and return the updated suite; the suite enters the unbound state

### Requirement: Suite delete cascades a PRIVATE dataset

Status: **Implemented**

When `DELETE /api/v1/test-suites/{id}` is called on a suite bound to a `PRIVATE` dataset, the system SHALL — within the same meta transaction that removes the suite — delete the bound `PRIVATE` dataset row. Test cases under that dataset cascade via the existing FK. The suite's runs, snapshots and TSMDs cascade in the meta database; deleting its PRIVATE dataset also cascades that dataset's test cases and revalidation tasks; its run-scoped analytics rows are excluded by tombstones, not physically deleted. The suite-delete on a `PUBLIC`-bound or unbound suite leaves the dataset untouched (unchanged baseline behavior).

#### Scenario: Contract cases
- **WHEN** an input or operation matches a case below
- **THEN** its expected result SHALL hold, including the stated failure and rollback behavior

| Case | When | Expected |
|---|---|---|
| Delete suite bound to PRIVATE dataset cascades dataset | `DELETE /api/v1/test-suites/{id}` on a suite bound to a PRIVATE dataset | the suite row SHALL be deleted; the bound PRIVATE dataset row SHALL be deleted; the PRIVATE dataset's test cases SHALL be cascade-deleted; suite-owned meta children (TSMDs, runs, snapshots) SHALL be cascade-deleted and the owned runs SHALL be tombstoned for analytics reads; the response SHALL be HTTP 200 with `{"deleted": true}` |
| Delete suite bound to PUBLIC dataset preserves dataset | `DELETE /api/v1/test-suites/{id}` on a suite bound to a PUBLIC dataset | the suite row SHALL be deleted; the PUBLIC dataset SHALL remain intact (still discoverable via `GET /api/v1/datasets/{id}` and the list endpoint, possibly bound to other suites) |
| Delete unbound suite touches no dataset | `DELETE /api/v1/test-suites/{id}` on a suite whose `datasetId IS NULL` | the suite row SHALL be deleted; no dataset SHALL be affected |
| PRIVATE-cascade is atomic with suite delete | any step of the PRIVATE-cascade delete path fails (dataset delete, test-case cascade, or any suite-owned cascade) | the meta transaction SHALL roll back; the suite, its bound PRIVATE dataset, and all cascaded meta children SHALL remain unchanged; analytics `run_deletions` tombstones already written for the suite's runs are on the analytics datasource and are NOT rolled back |
| Delete PUBLIC-bound TestSuite with children | `DELETE /api/v1/test-suites/{id}` for a suite with TSMDs and runs bound to a PUBLIC dataset containing test cases and revalidation tasks | SHALL remove the suite and its suite-owned meta children and return HTTP 200 with `{"deleted":true}`; the PUBLIC dataset, its test cases, and its revalidation tasks SHALL remain intact |
| Delete PRIVATE-bound suite deletes its dataset children | client deletes a suite bound to a PRIVATE dataset | the suite, its suite-owned meta children, the PRIVATE dataset, its test cases, and its revalidation tasks SHALL be deleted in the same meta transaction |
| Delete unbound suite affects no dataset | client deletes a suite whose `datasetId` is null | only the suite and its suite-owned children SHALL be removed; no dataset or dataset-owned test case SHALL be deleted |
| PRIVATE suite cascade rolls back on a meta deletion failure | a meta deletion step fails while deleting a PRIVATE-bound suite and its dataset | the meta transaction SHALL roll back, preserving the suite, dataset, and their meta children |

### Requirement: Get TestSuite by id
The service SHALL allow retrieving a TestSuite by its id.
Status: **Implemented**

#### Scenario: Existing id
- **WHEN** client calls `GET /api/v1/test-suites/{id}` for an existing TestSuite
- **THEN** system SHALL return the TestSuite

#### Scenario: Missing id
- **WHEN** client calls `GET /api/v1/test-suites/{id}` for a non-existent TestSuite
- **THEN** system SHALL respond with HTTP 404

### Requirement: Create a TestSuite
The service SHALL allow creating a new TestSuite. The request body SHALL accept `suiteType` (optional, defaults to `DEPLOYMENT`) and `datasetId` (optional — nullable FK to `datasets.id`). For `DEPLOYMENT` suites: `requestTemplate`, `inputBindings`, `deploymentRef`, `endpointRef` (existing behavior — `deploymentRef` hard-required, `endpointRef`/`requestTemplate` soft-validated). For `MCP_TOOL` suites: `inputBindings`, `mcpDeploymentRef` (hard-required), `toolRef` (hard-required), `argumentTemplate` (soft-validated — null produces warning). For `ROUTE` suites: `routesRef` (hard-required), `endpointRef` and `requestTemplate` (both hard-required), `inputBindings`, `responseColumns`, `additionalRequests`, `requestName` (see "Type-specific field validation" and "Route reference on ROUTE suites"). `testCaseSchema` SHALL NOT appear on the suite request — it lives on the referenced dataset. `disabledTestCaseIds` SHALL NOT appear on the suite request — the runnable subset is narrowed by `testCaseFilter` (see `suite-test-case-filter`). The system SHALL perform type-specific validation and suite-level soft validation, sourcing the dataset's schema via `DatasetSchemaProvider` for binding cross-checks. Additionally, the system SHALL support cloning an existing suite via `POST /api/v1/test-suites/{sourceId}/clone` (see `test-suite-clone` spec).
Status: **Implemented**

#### Scenario: Valid DEPLOYMENT payload
- **WHEN** client calls `POST /api/v1/test-suites` with a valid body including `datasetId`, `deploymentRef`, `requestTemplate`, and `inputBindings` (see "Type-specific field validation" requirement for `deploymentRef` hard-requirement and `endpointRef`/`requestTemplate` soft-validation rules)
- **THEN** system SHALL create a new TestSuite with `suiteType = DEPLOYMENT`, perform suite-level soft validation against the dataset's schema, and return the created entity including `isValid` and `validationWarnings`

#### Scenario: Valid MCP_TOOL payload
- **WHEN** client calls `POST /api/v1/test-suites` with `"suiteType": "MCP_TOOL"`, valid `datasetId`, `mcpDeploymentRef`, `toolRef`, and `inputBindings`
- **THEN** system SHALL create a new TestSuite with `suiteType = MCP_TOOL`, perform MCP-specific validation against the dataset's schema, and return the created entity

#### Scenario: Valid ROUTE payload
- **WHEN** client calls `POST /api/v1/test-suites` with `"suiteType": "ROUTE"`, valid `datasetId`, `routesRef`, `endpointRef`, `requestTemplate` and optional `inputBindings`
- **THEN** system SHALL create a new TestSuite with `suiteType = ROUTE`, perform suite-level soft validation against the dataset's schema, and return HTTP 201 with the created entity including `routesRef`, `isValid` and `validationWarnings`, and a null `deploymentRef`

#### Scenario: testCaseSchema in body is rejected or ignored
- **WHEN** client sends a create body containing a `testCaseSchema` field
- **THEN** system SHALL ignore the field (per Jackson default) or respond with HTTP 400 if strict-binding is enabled; in either case the field SHALL NOT influence the persisted suite (schema is owned by the dataset)

#### Scenario: disabledTestCaseIds in body is ignored
- **WHEN** client sends a create or update body containing a `disabledTestCaseIds` field
- **THEN** system SHALL ignore the unknown field (unknown-property failure is disabled) and SHALL respond with the normal success status; the field SHALL NOT appear in the response and SHALL NOT influence which test cases the suite runs

#### Scenario: CreatedBy attribution
- **WHEN** `config.rest.security.mode=oidc` and an authenticated client creates a TestSuite
- **THEN** system SHALL store `createdBy` using the configured `security.jwt.user-claim`; when `security.jwt.resolve-user-name=true`, a resolved display name SHALL be used with the claim value as fallback

#### Scenario: Authenticated non-JWT author
- **WHEN** a suite is created by an authenticated non-anonymous, non-JWT principal
- **THEN** `createdBy` SHALL be that principal's name, without JWT display-name resolution

#### Scenario: Missing author is rejected in OIDC mode
- **WHEN** `config.rest.security.mode=oidc` and a request is not authenticated (no user detected)
- **THEN** system SHALL reject the request with HTTP 401

#### Scenario: Anonymous author without an available identity
- **WHEN** `config.rest.security.mode=none` and an unauthenticated client creates a TestSuite
- **THEN** system SHALL store `createdBy` as `anonymous`

#### Scenario: Embedded deployment and endpoint references (DEPLOYMENT only)
- **WHEN** client calls `POST /api/v1/test-suites` with `suiteType = DEPLOYMENT` and valid `deploymentRef` and `endpointRef`
- **THEN** system SHALL persist those objects as part of the TestSuite and return them in the response

#### Scenario: Clone via dedicated endpoint
- **WHEN** client calls `POST /api/v1/test-suites/{sourceId}/clone` with a valid clone request body
- **THEN** system SHALL deep-copy suite-level configuration (the cloned suite references the same dataset as the source by default; see `test-suite-clone` spec)

### Requirement: Update a TestSuite

Status: **Implemented**

The service SHALL allow updating an existing TestSuite by id. Suite type MAY be changed on update only between `DEPLOYMENT` and `ROUTE`; any change to or from `MCP_TOOL` SHALL be rejected. `datasetId` MAY be changed (re-binding the suite to a different dataset triggers synchronous re-validation against the new dataset's schema). When binding-relevant configuration fields change, the system SHALL perform synchronous suite-level re-validation; suite PUTs SHALL NOT create a `RevalidationTask`; dataset schema updates create and execute those tasks synchronously (see `datasets`).

Suite PUT SHALL implement optimistic locking against the suite's own version, independently of the optional dataset-version If-Match used by imports. Suite PUT SHALL accept a non-null `createdBy` replacement; create attribution follows [security](../security/spec.md).

#### Scenario: Contract cases
- **WHEN** an input or operation matches a case below
- **THEN** its expected result SHALL hold, including the stated failure and rollback behavior

| Case | When | Expected |
|---|---|---|
| Existing id | `PUT /api/v1/test-suites/{id}` with a valid body | SHALL update the existing TestSuite, recalculate suite-level `isValid` and `validationWarnings` against the referenced dataset's schema, and return the updated entity |
| Missing id | `PUT /api/v1/test-suites/{id}` for a non-existent TestSuite | SHALL respond with HTTP 404 |
| Suite type change rejected | `PUT /api/v1/test-suites/{id}` changing `suiteType` to or from `MCP_TOOL` | SHALL respond with HTTP 400 with error code `VALIDATION_ERROR` |
| Suite type switch DEPLOYMENT ↔ ROUTE | `PUT /api/v1/test-suites/{id}` with the other HTTP `suiteType` and a payload valid for it | SHALL update `suiteType` and the target ref and return the updated entity |
| Rebind to different dataset | PUT with a `datasetId` differing from the stored value, the current suite is unbound or PUBLIC-bound, and the new dataset exists and allows the binding | SHALL update `datasetId`, re-run synchronous suite validation against the new dataset's schema, recalculate `isValid` and `validationWarnings`, and return the updated suite |
| Update MCP suite toolRef | client updates `toolRef` of an MCP_TOOL suite (different inputSchema) | SHALL recalculate suite-level `isValid` and `validationWarnings` synchronously; test case validity is not affected (test case validity is driven by dataset schema, not MCP tool schema) |
| Update MCP suite argumentTemplate | client updates `argumentTemplate` of an MCP_TOOL suite | SHALL recalculate suite-level `isValid` and `validationWarnings` synchronously (argument variables re-extracted, bindings re-checked) |
| Update embedded refs (DEPLOYMENT only) | client updates `deploymentRef` and/or `endpointRef` of an existing DEPLOYMENT TestSuite | SHALL persist the updated embedded objects and recalculate `isValid` and `validationWarnings` |
| Update a ROUTE suite's routesRef | `PUT /api/v1/test-suites/{id}` on a ROUTE suite with a different valid `routesRef` and/or updated `endpointRef` / `requestTemplate` | SHALL persist the updated values, recalculate `isValid` and `validationWarnings`, and return the updated entity with the new `routesRef`; the hard-validation rules of "Type-specific field validation" apply to the PUT body |
| Update inputBindings | client updates `inputBindings` of an existing TestSuite (any type) | SHALL recalculate `isValid` and `validationWarnings` synchronously (bindings re-checked against the dataset's schema and the suite's template variables) |
| Suite PUT does not create a dataset revalidation task | any suite PUT completes (including binding-relevant changes) | SHALL NOT create a `RevalidationTask`; suite-side validation is synchronous, and dataset schema updates create and execute their tasks synchronously |
| Successful update with correct version | PUT with If-Match matching current version | SHALL update and increment version; response SHALL include ETag and version field |
| Version conflict | client updates a suite with If-Match that does not match the current suite version | SHALL respond with HTTP 409 Conflict and error code VERSION_CONFLICT |
| Update endpointRef triggers synchronous suite-level re-validation | client updates `endpointRef` schema on an existing suite | SHALL re-run synchronous suite-level validation (`SuiteValidationService`) against the referenced dataset's schema, update `isValid`/`validationWarnings`, and return HTTP 200 with the updated suite; SHALL NOT create a dataset-rooted `RevalidationTask` or return HTTP 202 |

### Requirement: Delete a TestSuite
The service SHALL allow deleting a TestSuite by id. The deletion SHALL cascade to suite-owned meta children (runs and snapshots, the suite's Metric Set links and its PRIVATE Metric Set with that set's TSMDs); attached PUBLIC Metric Sets SHALL be preserved. If the referenced dataset is PRIVATE, it and its test cases SHALL be deleted in the same meta transaction. A PUBLIC dataset and its test cases SHALL be preserved; an unbound suite touches no dataset. Run-scoped analytics rows SHALL be excluded by tombstones, not physically cascade-deleted. The delete response SHALL NOT include a `deletedTestCases` count. Before the suite row is deleted (and its runs cascade via the meta-DB foreign key), the system SHALL write an analytics tombstone (see `run-analytics-deletion`) for every run owned by the suite, so those runs' analytics rows become excluded from reads the same as a run deleted individually via `DELETE /api/v1/test-suite-runs/{id}`.
Status: **Implemented**

#### Scenario: Existing id
- **WHEN** client calls `DELETE /api/v1/test-suites/{id}` for an existing TestSuite
- **THEN** system SHALL delete the suite and its owned children (runs, its PRIVATE Metric Set and that set's TSMDs); the response SHALL be HTTP 200 with `{"deleted": true}` and SHALL NOT carry `deletedTestCases`

#### Scenario: Deleting a PUBLIC-bound suite preserves dataset test cases
- **WHEN** system deletes a TestSuite bound to a PUBLIC dataset
- **THEN** it SHALL delete suite-owned meta children, tombstone the owned runs for analytics reads, and preserve the dataset and its test cases

#### Scenario: Missing id
- **WHEN** client calls `DELETE /api/v1/test-suites/{id}` for a non-existent TestSuite
- **THEN** system SHALL respond with HTTP 404

#### Scenario: Suite deletion tombstones every owned run's analytics data
- **WHEN** a suite with one or more test suite runs is deleted
- **THEN** an analytics tombstone SHALL be written for each of the suite's run ids before the suite row (and its runs, via cascade) is deleted, so every one of those runs' analytics rows becomes excluded from reads

#### Scenario: Meta delete failure after tombstones were written is retryable
- **WHEN** a suite delete writes tombstones for some or all of the suite's runs and then the meta-DB delete fails (e.g. the transaction rolls back)
- **THEN** the suite and its runs SHALL remain, the operation SHALL be retryable by calling `DELETE /api/v1/test-suites/{id}` again, and the retry SHALL write no duplicate tombstones (the tombstone insert is idempotent) and SHALL complete the suite delete

#### Scenario: Tombstone write failure partway through the run list is retryable
- **WHEN** the tombstone write fails for one of the suite's runs after earlier runs' tombstones were written
- **THEN** the suite row SHALL NOT be deleted, and calling `DELETE /api/v1/test-suites/{id}` again SHALL no-op the existing tombstones, write the missing ones, and complete the delete

#### Scenario: Suite with no runs deletes without any tombstone write
- **WHEN** a suite with zero test suite runs is deleted
- **THEN** no analytics tombstone write SHALL be attempted

### Requirement: Suite delete response shape
The suite delete endpoint SHALL respond with HTTP 200 (or 204 per project convention) and a body containing only the deleted suite's `id` (and `name`, `version`, timestamps if the project's delete-response convention so dictates). The body SHALL NOT include a `deletedTestCases` count.
Status: **Planned**

#### Scenario: Delete response excludes deletedTestCases
- **WHEN** client deletes a TestSuite and the response carries a body
- **THEN** the body SHALL NOT include a `deletedTestCases` field; test cases are not owned by the suite and are not affected by suite deletion

### Requirement: Unique TestSuite name
The service SHALL enforce that TestSuite `name` is unique across all suites (case-insensitive). `"MyTest"` and `"mytest"` are considered duplicates. Create and update SHALL reject requests that would result in a duplicate name with HTTP 409 Conflict and error code `UNIQUE_CONSTRAINT_VIOLATION`. The error message SHALL include the duplicated name.

#### Scenario: Duplicate name on create
- **WHEN** client calls `POST /api/v1/test-suites` with a body whose `name` already exists for another TestSuite (case-insensitive match)
- **THEN** system SHALL respond with HTTP 409, error code `UNIQUE_CONSTRAINT_VIOLATION`, and message including the duplicated name

#### Scenario: Duplicate name on update
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a body whose `name` already exists for a different TestSuite (case-insensitive match, another id)
- **THEN** system SHALL respond with HTTP 409, error code `UNIQUE_CONSTRAINT_VIOLATION`, and message including the duplicated name

#### Scenario: Update to own current name succeeds
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a body whose `name` equals the suite's current name (no change, or only case change)
- **THEN** system SHALL accept the request and return HTTP 200 (no 409)

#### Scenario: Case variation is duplicate
- **WHEN** a TestSuite named `"Alpha"` exists and client creates a TestSuite named `"alpha"`
- **THEN** system SHALL respond with HTTP 409, error code `UNIQUE_CONSTRAINT_VIOLATION`

### Requirement: Valid JSON Schema for endpoint schemas

Status: **Implemented**

The service SHALL reject create/update requests when `endpointRef.requestBodySchema`, `endpointRef.responseBodySchema`, or any `endpointRef.parameters[i].schema` contains invalid JSON Schema (e.g. invalid `type` value). Validation SHALL be against JSON Schema Draft-07 rules (meta-schema or equivalent).

These schema checks SHALL apply to the suite's own endpoint and each `additionalRequests` endpoint; `testCasesDefinition` is not a test-case schema validation surface.

#### Scenario: Contract cases
- **WHEN** an input or operation matches a case below
- **THEN** its expected result SHALL hold, including the stated failure and rollback behavior

| Case | When | Expected |
|---|---|---|
| Invalid type in requestBodySchema | POST or PUT with `endpointRef.requestBodySchema` containing a property with invalid `type` (e.g. `"type": "abc"`) | SHALL respond with HTTP 400 and a clear validation error message |
| Invalid type in responseBodySchema | POST or PUT with `endpointRef.responseBodySchema` containing invalid `type` (e.g. root or property `"type": "abc"`) | SHALL respond with HTTP 400 and a clear validation error message |
| Invalid type in parameter schema | POST or PUT with `endpointRef.parameters[i].schema` containing invalid `type` | SHALL respond with HTTP 400 and a clear validation error message |
| Schema with $ref rejected (v1) | POST or PUT with any schema (requestBodySchema, responseBodySchema, parameters[i].schema) containing `$ref` keyword | SHALL respond with HTTP 400 and indicate `$ref` is not supported in v1 |
| Invalid schema prevents TestSuite save | client creates/updates TestSuite with malformed JSON Schema | SHALL respond HTTP 400 and NOT persist |

### Requirement: EndpointContractDto schemas are optional
The `endpointRef.requestBodySchema` and `endpointRef.responseBodySchema` fields SHALL be optional (nullable). It SHALL be possible to define a TestSuite with only a `requestTemplate` and no endpoint schemas. Schemas improve usability via validation but are not required.

#### Scenario: Create TestSuite without endpoint schemas
- **WHEN** client creates a TestSuite with `endpointRef` containing `method` and `relativeUrlPattern` but no `requestBodySchema` or `responseBodySchema`
- **THEN** system SHALL accept the request

#### Scenario: Schema-based validation is skipped when schema absent
- **WHEN** `endpointRef.requestBodySchema` is null
- **THEN** system SHALL skip template-vs-schema validation (no schema warnings generated)

### Requirement: Suite-level soft validation (`isValid` + `validationWarnings`)

Status: **Implemented**

The TestSuite response SHALL include `isValid` (boolean) and `validationWarnings` (structured list, same format as TestCase validation warnings). Suite-level validation covers **configuration correctness only**. Test-case presence is **not** a component of stored suite validity and does not affect `isValid` or `validationWarnings` in the suite GET response. A bound suite with zero runnable test cases MAY be `isValid = true`; the run path enforces the presence requirement at run-creation time (see `test-suite-runs` spec).

Suite-level configuration correctness covers: template + bindings, cross-checked against the **referenced dataset's** `testCaseSchema` (resolved via `DatasetSchemaProvider`) and the suite's `responseColumns` / `endpointRef`, plus score metric references in `overallScore` / `testCaseOverallScore` checked against the suite's metric definition names (see "Score metric reference validation"). This dimension is **independent of test case data**.

`isValid` SHALL be `true` only when the configuration dimension produces no warnings. `isValid` SHALL be recalculated on every suite create, update or clone, and on dataset bind/detach and dataset schema revalidation (Phase 2); score-reference warnings are additionally refreshed on metric definition create/update/delete. TestCase `isValid` (test-case **data** validation) is owned by the test-case domain and is never triggered by suite validation — the configuration and data layers remain independent.

#### Scenario: Contract cases
- **WHEN** an input or operation matches a case below
- **THEN** its expected result SHALL hold, including the stated failure and rollback behavior

| Case | When | Expected |
|---|---|---|
| Create returns suite validation result | client creates a TestSuite with `requestTemplate` and `inputBindings` | the response SHALL include `isValid` and `validationWarnings` reflecting suite-level configuration checks (urlTemplate, binding coverage, binding references against the dataset's schema, template conformance to endpoint schema) |
| Update recalculates suite validation | client updates `requestTemplate`, `inputBindings`, `endpointRef`, `responseColumns`, or `datasetId` | SHALL recalculate `isValid` and `validationWarnings` for the suite against the (possibly newly-bound) dataset's schema |
| Suite valid — no warnings | all suite-level configuration checks pass (urlTemplate valid, all required variables bound, all bindings reference fields in the dataset's schema and template variables, template conforms to endpoint schema) | `isValid` SHALL be `true` and `validationWarnings` SHALL be empty |
| Suite invalid — configuration warnings produced | any suite-level configuration check fails (e.g., urlTemplate null, required variable unbound, binding references field not in dataset schema) | `isValid` SHALL be `false` and `validationWarnings` SHALL contain structured warning objects (`fieldName`, `path`, `message`, optional `code`) |
| Suite with no request template produces warning | TestSuite has `requestTemplate: null` | `isValid` SHALL be `false` and `validationWarnings` SHALL include a warning ("urlTemplate is required for request assembly") — same as when `requestTemplate` is non-null but `urlTemplate` is null |
| Bound suite with no test cases is still config-valid | a bound suite's configuration is valid but the referenced dataset has no test cases, or all are invalid, or none match the suite's `testCaseFilter` | `isValid` SHALL be `true` and `validationWarnings` SHALL be empty (test-case presence is not a suite-validity concern; the run path enforces it separately) |
| Unbound suite is not subject to the runnable-test-case rule | a suite has `datasetId == null` | `isValid` SHALL reflect configuration checks only and SHALL NOT carry a `NO_TEST_CASES` warning |
| Suite revalidated when dataset schema changes | the referenced dataset's `testCaseSchema` is updated (via dataset PUT) and the dataset-rooted `RevalidationTask` runs Phase 2 | the suite's `isValid` and `validationWarnings` SHALL be refreshed by the task's per-suite handler, reflecting configuration correctness against the new schema (see `datasets` spec for Phase 2 semantics) |
| Creating a test case does not change suite validity | a test case is created in a dataset | the `isValid` and `validationWarnings` of any suite bound to that dataset SHALL remain unchanged |
| Deleting a test case does not change suite validity | a test case is deleted from a dataset | the `isValid` and `validationWarnings` of any suite bound to that dataset SHALL remain unchanged |

### Requirement: No stored roles in field definitions
The service SHALL NOT store role annotations (INPUT, FACT) on field definitions. Field roles are emergent — derived by clients from `inputBindings` (fields referenced by bindings = inputs, fields without bindings = fact candidates).

#### Scenario: Field role derivation
- **WHEN** client requests a TestSuite with `testCaseSchema` and `inputBindings`
- **THEN** the response SHALL NOT include role information in field definitions; clients derive roles from bindings

### Requirement: Parameter definitions have required in
The service SHALL reject create/update requests when any entry in `endpointRef.parameters` has missing or null `in` (query, path, or header).

#### Scenario: Parameter without in
- **WHEN** client sends `endpointRef.parameters` with an entry that has null or missing `in`
- **THEN** system SHALL respond with HTTP 400 and indicate the invalid parameter

#### Scenario: Parameter with invalid in value
- **WHEN** client sends `endpointRef.parameters` with an entry that has an unsupported `in` value (e.g. `"cookie"`)
- **THEN** system SHALL respond with HTTP 400 (Bean Validation rejects invalid enum)

### Requirement: Suite type discriminator

The `test_suites` table SHALL have a `suite_type VARCHAR(20) NOT NULL DEFAULT 'DEPLOYMENT'` column that discriminates between HTTP deployment suites, MCP tool suites and global DIAL Core Route suites. Valid values: `DEPLOYMENT`, `MCP_TOOL`, `ROUTE`.
Status: **Implemented**

#### Scenario: Existing suites default to DEPLOYMENT
- **WHEN** the migration runs on an existing database with test suites
- **THEN** all existing suites SHALL have `suite_type = 'DEPLOYMENT'`

#### Scenario: Create HTTP suite without specifying type
- **WHEN** client calls `POST /api/v1/test-suites` without `suiteType` field
- **THEN** the system SHALL default `suiteType` to `DEPLOYMENT`

#### Scenario: Create MCP suite with explicit type
- **WHEN** client calls `POST /api/v1/test-suites` with `"suiteType": "MCP_TOOL"`
- **THEN** the system SHALL create a suite with `suite_type = 'MCP_TOOL'`

#### Scenario: Create ROUTE suite with explicit type
- **WHEN** client calls `POST /api/v1/test-suites` with `"suiteType": "ROUTE"` and a valid ROUTE payload (see "Type-specific field validation")
- **THEN** the system SHALL create a suite with `suite_type = 'ROUTE'` and return `"suiteType": "ROUTE"` in the 201 response

#### Scenario: MCP_TOOL suite type changes are rejected
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` changing `suiteType` to or from `MCP_TOOL`
- **THEN** the system SHALL return HTTP 400 with error code `VALIDATION_ERROR` and message indicating that suite type cannot be changed

#### Scenario: HTTP suite type may switch between DEPLOYMENT and ROUTE
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` changing `suiteType` between `DEPLOYMENT` and `ROUTE` with a payload valid for the new type (the old target ref omitted)
- **THEN** the system SHALL persist the new `suiteType`, replace the target reference (`deploymentRef` ↔ `routesRef`, the old one becoming null), re-validate the suite, and return HTTP 200
- **AND** existing runs are unaffected because each run keeps its own suite snapshot

### Requirement: SuiteType enum in data model

`TestSuite.suiteType` SHALL be typed as `SuiteType` enum (not `String`) in the data model class, and SHALL never be null in Java (`@Builder.Default` = `DEPLOYMENT`, matching the column default). `TestSuiteRecordMapper` SHALL map the DB value via `SuiteType.fromValue`, which SHALL throw `IllegalArgumentException` on unrecognized values (fail-fast). Code SHALL NOT branch on the enum directly: the type is resolved once per entry point into the sealed `SuiteTarget` / `SuiteDefinition` hierarchy (`SuiteTargetResolver`, `SuiteDefinitionResolver`, `SuiteTargets`, `SuiteDefinitions`) and consumers switch exhaustively on those (see `docs/patterns/suite-target.md`). The only direct `SuiteType` comparison outside the target package is the update-time immutability check.
Status: **Implemented**

#### Scenario: DEPLOYMENT suite type mapped from DB
- **WHEN** the DB row has `suite_type = 'DEPLOYMENT'`
- **THEN** `TestSuite.suiteType` is `SuiteType.DEPLOYMENT`

#### Scenario: MCP_TOOL suite type mapped from DB
- **WHEN** the DB row has `suite_type = 'MCP_TOOL'`
- **THEN** `TestSuite.suiteType` is `SuiteType.MCP_TOOL`

#### Scenario: Invalid suite type fails fast
- **WHEN** the DB row has an unrecognized `suite_type` value
- **THEN** `SuiteType.fromValue()` throws `IllegalArgumentException`

#### Scenario: ROUTE suite type mapped from DB
- **WHEN** the DB row has `suite_type = 'ROUTE'`
- **THEN** `TestSuite.suiteType` is `SuiteType.ROUTE`

#### Scenario: Branching goes through the sealed target model
- **WHEN** a component (worker, validation service, try-it-out, template variable service, CLI) needs to distinguish HTTP from MCP suites, or DEPLOYMENT from ROUTE targets
- **THEN** it switches exhaustively on `SuiteDefinition` (`HttpSuite`/`McpSuite`) or `SuiteTarget` (`DeploymentTarget`/`RouteTarget`/`McpToolTarget`) with no `default` arm, rather than comparing `SuiteType` constants

---

### Requirement: MCP deployment reference on MCP suites

MCP test suites SHALL store a `mcp_deployment_ref JSONB` containing the MCP-capable deployment metadata: `id` (required), `type` (required — `dial-toolset` or `dial-application`), `name` (optional), `transport` (optional). This reference can point to either a DIAL toolset or an application with MCP interface.
Status: **Implemented**

#### Scenario: MCP suite with mcpDeploymentRef
- **WHEN** client creates an MCP suite with `mcpDeploymentRef: {"id": "confluence-search", "type": "dial-toolset", "name": "Confluence Search"}`
- **THEN** the system SHALL persist the reference and return it in responses

#### Scenario: mcpDeploymentRef required for MCP suites
- **WHEN** client creates or updates an MCP suite without `mcpDeploymentRef`
- **THEN** the system SHALL return HTTP 400 with error code `VALIDATION_ERROR`

#### Scenario: MCP suite with application mcpDeploymentRef
- **WHEN** client creates an MCP suite with `mcpDeploymentRef: {"id": "text-classifier", "type": "dial-application", "name": "Text Classifier"}`
- **THEN** the system SHALL persist the reference (applications with MCP interface use the same invocation path as toolsets)

#### Scenario: mcpDeploymentRef null for DEPLOYMENT suites
- **WHEN** client creates a DEPLOYMENT suite with `mcpDeploymentRef` field present
- **THEN** the system SHALL ignore the field (DEPLOYMENT suites do not use mcpDeploymentRef)

### Requirement: Tool reference on MCP suites

MCP test suites SHALL store a `tool_ref JSONB` containing the selected tool's metadata: `name` (required), `description` (optional), `inputSchema` (Map, required), `outputSchema` (Map, nullable).
Status: **Implemented**

#### Scenario: MCP suite with toolRef
- **WHEN** client creates an MCP suite with `toolRef: {"name": "confluence_search", "inputSchema": {...}}`
- **THEN** the system SHALL persist the reference and return it in responses

#### Scenario: toolRef required for MCP suites
- **WHEN** client creates or updates an MCP suite without `toolRef`
- **THEN** the system SHALL return HTTP 400 with error code `VALIDATION_ERROR`

#### Scenario: toolRef includes inputSchema
- **WHEN** client creates an MCP suite with toolRef
- **THEN** `toolRef.inputSchema` SHALL be present (used for argument form generation and validation)

#### Scenario: toolRef includes optional outputSchema
- **WHEN** the selected tool has an `outputSchema`
- **THEN** client SHALL include it in `toolRef.outputSchema` (used for response column suggestions)

### Requirement: Argument template on MCP suites

MCP test suites SHALL store an `argument_template JSONB` containing the tool call argument template with `${{variable}}` placeholders and constant values. This is the MCP equivalent of `requestTemplate` for HTTP suites.
Status: **Implemented**

#### Scenario: MCP suite with argumentTemplate
- **WHEN** client creates an MCP suite with `argumentTemplate: {"arguments": {"query": "${{search_query}}", "limit": 10}}`
- **THEN** the system SHALL persist the template and return it in responses

#### Scenario: argumentTemplate structure
- **WHEN** an argument template is provided
- **THEN** it SHALL contain an `arguments` map where values are either constants or `${{variable}}` / `${{variable:default}}` placeholders

#### Scenario: argumentTemplate null for DEPLOYMENT suites
- **WHEN** client creates a DEPLOYMENT suite with `argumentTemplate` field present
- **THEN** the system SHALL ignore the field

### Requirement: Type-specific field validation

The system SHALL validate that suites have the correct fields for their type. For `ROUTE` suites the validation is stricter than for the other types: `routesRef`, `endpointRef` and `requestTemplate` are **hard-required**, and the DEPLOYMENT/MCP-specific fields are **rejected** (HTTP 400) rather than ignored. `routesRef` on a `DEPLOYMENT` or `MCP_TOOL` suite is likewise rejected. All violations are HTTP 400 with error code `VALIDATION_ERROR`; for a ROUTE suite the checks run in this order and the first violation is reported: `routesRef`, `endpointRef`, `requestTemplate` required; then `deploymentRef`, `mcpDeploymentRef`, `toolRef`, `argumentTemplate` must be empty (bean validation of `routesRef.name` runs before all of them).
Status: **Implemented**

#### Scenario: DEPLOYMENT suite follows existing soft-validation pattern
- **WHEN** client creates a DEPLOYMENT suite
- **THEN** existing validation rules SHALL apply unchanged: only `deploymentRef` is hard-required (HTTP 400 if absent); `endpointRef` and `requestTemplate` follow the existing soft-validation pattern (null produces `isValid = false` with validation warnings, not HTTP 400)

#### Scenario: DEPLOYMENT suite ignores MCP fields
- **WHEN** client creates a DEPLOYMENT suite with `mcpDeploymentRef`, `toolRef`, or `argumentTemplate`
- **THEN** the system SHALL ignore these fields (not persist them)

#### Scenario: MCP_TOOL suite requires mcpDeploymentRef and toolRef
- **WHEN** client creates an MCP_TOOL suite without `mcpDeploymentRef` or `toolRef`
- **THEN** the system SHALL return HTTP 400

#### Scenario: MCP_TOOL suite ignores HTTP fields
- **WHEN** client creates an MCP_TOOL suite with `deploymentRef`, `endpointRef`, or `requestTemplate`
- **THEN** the system SHALL ignore these fields (not persist them)

#### Scenario: MCP suite validation — argumentTemplate warning
- **WHEN** an MCP_TOOL suite has `argumentTemplate: null`
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a warning indicating argument template is recommended for tool evaluation

#### Scenario: ROUTE suite requires routesRef
- **WHEN** client creates a ROUTE suite without `routesRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `routesRef is required for ROUTE suites`

#### Scenario: ROUTE suite requires endpointRef
- **WHEN** client creates a ROUTE suite with `routesRef` but without `endpointRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `endpointRef is required for ROUTE suites`

#### Scenario: ROUTE suite requires requestTemplate
- **WHEN** client creates a ROUTE suite with `routesRef` and `endpointRef` but without `requestTemplate`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `requestTemplate is required for ROUTE suites`

#### Scenario: ROUTE suite rejects deploymentRef
- **WHEN** client creates or updates a ROUTE suite with a non-null `deploymentRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `deploymentRef must be empty for ROUTE suites`

#### Scenario: ROUTE suite rejects mcpDeploymentRef
- **WHEN** client creates or updates a ROUTE suite with a non-null `mcpDeploymentRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `mcpDeploymentRef must be empty for ROUTE suites`

#### Scenario: ROUTE suite rejects toolRef
- **WHEN** client creates or updates a ROUTE suite with a non-null `toolRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `toolRef must be empty for ROUTE suites`

#### Scenario: ROUTE suite rejects argumentTemplate
- **WHEN** client creates or updates a ROUTE suite with a non-null `argumentTemplate`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `argumentTemplate must be empty for ROUTE suites`

#### Scenario: routesRef rejected on DEPLOYMENT suite
- **WHEN** client creates or updates a DEPLOYMENT suite with a non-null `routesRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `routesRef must be empty for DEPLOYMENT suites`

#### Scenario: routesRef rejected on MCP_TOOL suite
- **WHEN** client creates or updates an MCP_TOOL suite with a non-null `routesRef`
- **THEN** the system SHALL return HTTP 400 `VALIDATION_ERROR` with message `routesRef must be empty for MCP_TOOL suites`

#### Scenario: ROUTE suite accepts the HTTP request contract
- **WHEN** client creates a ROUTE suite with `routesRef`, `endpointRef`, `requestTemplate` and any of `inputBindings`, `responseColumns`, `additionalRequests`, `requestName`
- **THEN** the system SHALL accept the request, persist those fields and return them in the response (a non-empty `additionalRequests` is allowed on ROUTE suites; only MCP_TOOL suites reject it)

#### Scenario: ROUTE soft validation follows the HTTP path
- **WHEN** a ROUTE suite is created or updated with a well-formed request template, bindings and endpoint schema
- **THEN** suite-level soft validation SHALL run the same HTTP checks as for a DEPLOYMENT suite (template variables, bindings against the dataset schema, endpoint schema, request chain), with `isValid` and `validationWarnings` computed from them
- **AND** the static request-model check for `/openai/v1/responses` and `/anthropic/v1/messages` SHALL produce no warning, because a ROUTE suite has no `deploymentRef` to compare against

### Requirement: MCP argument coverage against the tool input schema

MCP suite soft validation SHALL check `argumentTemplate.arguments` against `toolRef.inputSchema`, in
addition to the existing template-variable / binding / dataset-schema cross-checks.

Every property named in `inputSchema.required` SHALL be **satisfied**. A required argument is
satisfied when `argumentTemplate.arguments` contains an entry under that name whose **effective value**
is present and non-blank, where the effective value is resolved as follows:

- a constant value — used as-is; a `null`, empty, or whitespace-only string is **not** satisfied, and a
  non-string constant (number, boolean, object, array) is always satisfied;
- a `${{variable}}` placeholder — resolved through the suite's `inputBindings`, using the same
  precedence the run-time resolver applies: a binding carrying a `dataField` is satisfied; a binding
  carrying only a `constantValue` follows the constant rule above, and that constant wins even when
  the placeholder also declares an inline default; with no binding, a placeholder that declares no
  default is left to the existing unbound-variable check and SHALL NOT additionally produce an
  argument-coverage warning, while a placeholder that declares a default is satisfied only when that
  default is non-blank.

Each unsatisfied required argument SHALL produce one validation warning with `code = REQUIRED`,
`fieldName` = the argument name, and `path = "$.argumentTemplate.arguments"`, which makes the suite
`isValid = false`.

An argument name that is not declared in `inputSchema.properties` SHALL NOT produce a warning: JSON
Schema permits additional properties by default, and `toolRef.inputSchema` is a client-supplied
snapshot rather than a live read of the tool, so a stale snapshot must never invalidate a suite the
tool would accept.

The check SHALL degrade gracefully: when `toolRef` is absent, `toolRef.inputSchema` is absent, or the
schema declares no `properties`, the check SHALL produce no warnings.

The check SHALL apply to the top level of `inputSchema` only; `required` declared inside a nested
object property is out of scope and SHALL NOT be evaluated.

Because suite validity is recomputed on suite create/update, on clone, and on dataset-rooted
revalidation, the check SHALL apply on all three paths.

Status: **Implemented**

Implementation notes: `service.domain.McpArgumentValidator` (effective-value resolution, invoked from
`SuiteValidationService.validateMcpSuite`), `service.domain.JsonSchemaPropertyExtractor` (shared
`properties`/`required` reading, also used by `MetricDefinitionValidationService`), and
`TemplateVariableExtractor.parsePlaceholder` (single full-value placeholder parsing).

#### Scenario: Required argument saved with an empty constant
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]` and
  `argumentTemplate.arguments = {"repoName": ""}`
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a `REQUIRED` warning with
  `fieldName = "repoName"` and `path = "$.argumentTemplate.arguments"`

#### Scenario: Required argument missing from the template
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]` and
  `argumentTemplate.arguments` contains no `repoName` entry
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a `REQUIRED` warning with
  `fieldName = "repoName"`

#### Scenario: Required argument set to null
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]` and
  `argumentTemplate.arguments = {"repoName": null}`
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a `REQUIRED` warning with
  `fieldName = "repoName"`

#### Scenario: Required argument set to whitespace only
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]` and
  `argumentTemplate.arguments = {"repoName": "   "}`
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a `REQUIRED` warning with
  `fieldName = "repoName"`

#### Scenario: Required argument bound to a blank constant
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]`,
  `argumentTemplate.arguments = {"repoName": "${{repo}}"}`, and an `inputBindings` entry for `repo`
  whose `constantValue` is `""`
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a `REQUIRED` warning with
  `fieldName = "repoName"`

#### Scenario: Required argument bound to a data field
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]`,
  `argumentTemplate.arguments = {"repoName": "${{repo}}"}`, and an `inputBindings` entry for `repo`
  whose `dataField` names a field present in the dataset's `testCaseSchema`
- **THEN** no argument-coverage warning SHALL be produced for `repoName`

#### Scenario: Optional argument left empty
- **WHEN** an MCP_TOOL suite declares `branch` in `inputSchema.properties` but not in
  `inputSchema.required`, and `argumentTemplate.arguments = {"repoName": "dial", "branch": ""}`
- **THEN** no warning SHALL be produced for `branch`

#### Scenario: Argument not declared by the tool
- **WHEN** `argumentTemplate.arguments` contains an entry whose name is absent from
  `inputSchema.properties`
- **THEN** no argument-coverage warning SHALL be produced for that argument

#### Scenario: Required argument whose placeholder carries a blank default
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]`,
  `argumentTemplate.arguments = {"repoName": "${{repo:}}"}`, and no binding for `repo`
- **THEN** `isValid` SHALL be `false` and `validationWarnings` SHALL include a `REQUIRED` warning with
  `fieldName = "repoName"`

#### Scenario: Required argument whose placeholder carries a usable default
- **WHEN** an MCP_TOOL suite has `toolRef.inputSchema.required = ["repoName"]`,
  `argumentTemplate.arguments = {"repoName": "${{repo:main}}"}`, and no binding for `repo`
- **THEN** no argument-coverage warning SHALL be produced for `repoName`

#### Scenario: Tool schema absent or without properties
- **WHEN** an MCP_TOOL suite has no `toolRef`, a `toolRef` without `inputSchema`, or an `inputSchema`
  declaring no `properties`
- **THEN** the argument-coverage check SHALL contribute no warnings and `isValid` SHALL be determined
  by the other MCP checks alone

#### Scenario: Nested required properties are not evaluated
- **WHEN** `inputSchema.properties.filters` is an object schema declaring its own `required` list, and
  the corresponding argument value supplies an object missing one of those nested properties
- **THEN** no argument-coverage warning SHALL be produced for the nested property

#### Scenario: Coverage re-checked on clone and revalidation
- **WHEN** an MCP_TOOL suite with an unsatisfied required argument is cloned, or its bound dataset's
  `testCaseSchema` is updated and the dataset-rooted revalidation task refreshes the suite
- **THEN** the resulting suite's `isValid` SHALL be `false` with the same `REQUIRED` warning

### Requirement: Suite response includes type and MCP fields

The `TestSuiteResponseDto` SHALL include `suiteType`, the MCP-specific fields when applicable, and `routesRef` (a `{ name }` object, non-null only for ROUTE suites).
Status: **Implemented**

#### Scenario: DEPLOYMENT suite response
- **WHEN** client retrieves a DEPLOYMENT suite
- **THEN** the response SHALL include `"suiteType": "DEPLOYMENT"` and the existing HTTP fields (`deploymentRef`, `endpointRef`, `requestTemplate`)
- **AND** MCP fields SHALL be null/absent
- **AND** `routesRef` SHALL be null/absent

#### Scenario: MCP_TOOL suite response
- **WHEN** client retrieves an MCP_TOOL suite
- **THEN** the response SHALL include `"suiteType": "MCP_TOOL"`, `mcpDeploymentRef`, `toolRef`, `argumentTemplate`
- **AND** HTTP fields SHALL be null/absent
- **AND** `routesRef` SHALL be null/absent

#### Scenario: ROUTE suite response
- **WHEN** client retrieves a ROUTE suite (`GET /api/v1/test-suites/{id}`, or as a list item)
- **THEN** the response SHALL include `"suiteType": "ROUTE"`, `routesRef`, `endpointRef`, `requestTemplate` and the other HTTP configuration fields (`inputBindings`, `responseColumns`, `requestName`, `additionalRequests`)
- **AND** `deploymentRef` SHALL be null/absent
- **AND** MCP fields (`mcpDeploymentRef`, `toolRef`, `argumentTemplate`) SHALL be null/absent

#### Scenario: DEPLOYMENT response has null routesRef
- **WHEN** client retrieves a DEPLOYMENT suite
- **THEN** `routesRef` SHALL be null/absent in the response

### Requirement: Deployment reference carries an optional `type`
The DEPLOYMENT suite's `deploymentRef` object SHALL support an optional `type` field alongside its existing `id`, `name`, and `version` fields. `type` is a free-text string with a maximum length of 50 characters that conveys the deployment kind (expected values `dial-model` or `dial-application`). The field is OPTIONAL: it MUST NOT be required, and its absence is valid. When supplied on create/update/clone, the system SHALL persist `type` and return it on read; when omitted, the system SHALL treat and return it as `null`. The field SHALL round-trip both on the suite (`deploymentRef` in the suite response) and inside the frozen run snapshot (`suiteSnapshot.deploymentRef` on a test suite run).
Status: **Implemented**

#### Scenario: Create suite with deployment type persists and returns it
- **WHEN** client calls `POST /api/v1/test-suites` for a DEPLOYMENT suite with `deploymentRef.type = "dial-application"`
- **THEN** the created suite is persisted with that `type` and a subsequent `GET /api/v1/test-suites/{id}` returns `deploymentRef.type = "dial-application"`

#### Scenario: Deployment type is optional
- **WHEN** client creates or updates a DEPLOYMENT suite with a `deploymentRef` that omits `type`
- **THEN** the request succeeds (no HTTP 400 for the missing `type`) and reading the suite back returns `deploymentRef.type = null`

#### Scenario: Deployment type appears in the run snapshot
- **WHEN** a test suite run is created from a suite whose `deploymentRef.type = "dial-model"`
- **THEN** reading the run's detail returns `suiteSnapshot.deploymentRef.type = "dial-model"`

#### Scenario: Deployment type exceeding the length limit is rejected
- **WHEN** client submits a `deploymentRef.type` longer than 50 characters
- **THEN** the system responds with HTTP 400 (`VALIDATION_ERROR`)

### Requirement: Suite list filtering by type

The list endpoint SHALL support filtering by suite type.
Status: **Implemented**

#### Scenario: Filter by DEPLOYMENT type
- **WHEN** client calls `GET /api/v1/test-suites?filter=suiteType:eq:DEPLOYMENT`
- **THEN** the system SHALL return only DEPLOYMENT suites

#### Scenario: Filter by MCP_TOOL type
- **WHEN** client calls `GET /api/v1/test-suites?filter=suiteType:eq:MCP_TOOL`
- **THEN** the system SHALL return only MCP_TOOL suites

#### Scenario: Filter by ROUTE type
- **WHEN** client calls `GET /api/v1/test-suites?filter=suiteType:eq:ROUTE`
- **THEN** the system SHALL return only ROUTE suites

#### Scenario: No filter returns all types
- **WHEN** client calls `GET /api/v1/test-suites` without suiteType filter
- **THEN** the system SHALL return DEPLOYMENT, MCP_TOOL and ROUTE suites

### Requirement: Test suite supports detach-dataset action
The system SHALL expose a `detach-dataset` action endpoint on the test-suite resource at `POST /api/v1/test-suites/{id}/detach-dataset`. Full contract is defined in the `detach-dataset` capability spec.

#### Scenario: Detach action is available on the test-suite resource
- **WHEN** a client calls `POST /api/v1/test-suites/{id}/detach-dataset`
- **THEN** the system processes the request according to the `detach-dataset` capability spec and returns `TestSuiteResponseDto`

### Requirement: Per-suite `overallScore` on the suite API
The suite create and update request bodies SHALL accept an optional `overallScore` field — a JSON object holding a structured-query `StructuredQuery` expression that defines the run-level `overall` metric score for the suite. The system SHALL persist it verbatim to `test_suites.overall_score` (JSONB) and SHALL return it, as a JSON object, on the suite read (`GET`) and in create/update responses. When omitted or `null`, the column SHALL be left/stored as NULL, preserving the built-in default behavior (see `metric-score-statistics`). `overallScore` SHALL affect suite validity only through score metric reference validation (see "Score metric reference validation"). The expression SHALL be stored opaquely and SHALL NOT be validated as a runnable query at write time (a malformed or non-runnable expression surfaces at run-level computation, not at suite persistence).
Status: **Implemented**

#### Scenario: Set overallScore on update and read it back
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with an `overallScore` object referencing one specific metric column (`metric::<metricName>::<outputField>`)
- **THEN** system SHALL respond HTTP 200 with the updated suite whose `overallScore` equals the submitted object, and a subsequent `GET /api/v1/test-suites/{id}` SHALL return the same `overallScore`

#### Scenario: Set overallScore on create
- **WHEN** client calls `POST /api/v1/test-suites` with a valid body including an `overallScore` object
- **THEN** system SHALL create the suite persisting `overall_score` and return it in the response body

#### Scenario: Omitted overallScore leaves the column null
- **WHEN** client creates or updates a suite without an `overallScore` field
- **THEN** system SHALL store `overall_score` as NULL and the suite response SHALL omit `overallScore` (or return it as null)

#### Scenario: overallScore does not affect suite validity
- **WHEN** client sets an `overallScore` whose metric references all resolve, on an otherwise valid suite
- **THEN** the suite's `isValid` and `validationWarnings` SHALL be unchanged by the presence of `overallScore`

### Requirement: Per-suite `overallScoreThreshold` on the suite API
The suite create and update request bodies SHALL accept an optional `overallScoreThreshold` field — a numeric value (same type as the computed run-level `overall` metric score result) that a client can compare a run's `overall` score against, and that the system uses to derive a per-row `passed` value on each run's `EvalSummary` rows (see `eval-summary-scoring`). The system SHALL persist it verbatim to `test_suites.overall_score_threshold` (`DOUBLE PRECISION`) and SHALL return it on the suite read (`GET`) and in create/update responses. When omitted or `null`, the column SHALL be left/stored as NULL. `overallScoreThreshold` SHALL NOT affect suite validity (`isValid`/`validationWarnings`); suite validity remains configuration-only. The system SHALL reject a value outside the inclusive range `0.0`–`1.0` with HTTP 400 `VALIDATION_ERROR` at write time and SHALL NOT persist it. At snapshot time (run start), the suite's current `overallScoreThreshold` SHALL be captured into the run's `SuiteSnapshotDto` (see `suite-run-snapshot`) and used thereafter to compute each row's `passed`; the system SHALL NOT perform any comparison against the run-level computed `overall` metric score result itself — evaluating the threshold against that run-level aggregate remains a client-side concern.
Status: **Implemented**

#### Scenario: Set overallScoreThreshold on update and read it back
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with an `overallScoreThreshold` numeric value
- **THEN** system SHALL respond HTTP 200 with the updated suite whose `overallScoreThreshold` equals the submitted value, and a subsequent `GET /api/v1/test-suites/{id}` SHALL return the same `overallScoreThreshold`

#### Scenario: Set overallScoreThreshold on create
- **WHEN** client calls `POST /api/v1/test-suites` with a valid body including an `overallScoreThreshold` value
- **THEN** system SHALL create the suite persisting `overall_score_threshold` and return it in the response body

#### Scenario: Omitted overallScoreThreshold leaves the column null
- **WHEN** client creates or updates a suite without an `overallScoreThreshold` field
- **THEN** system SHALL store `overall_score_threshold` as NULL and the suite response SHALL omit `overallScoreThreshold` (or return it as null)

#### Scenario: overallScoreThreshold does not affect suite validity
- **WHEN** client sets `overallScoreThreshold` on an otherwise valid suite
- **THEN** the suite's `isValid` and `validationWarnings` SHALL be unchanged by the presence or value of `overallScoreThreshold`

#### Scenario: Clone inherits the source threshold
- **WHEN** a suite carrying an `overallScoreThreshold` is cloned
- **THEN** the cloned suite SHALL inherit the same `overallScoreThreshold` (as with `overallScore`)

#### Scenario: Value outside 0.0-1.0 is rejected
- **WHEN** client submits `overallScoreThreshold` less than `0.0` or greater than `1.0` on create or update
- **THEN** system SHALL respond HTTP 400 `VALIDATION_ERROR` and SHALL NOT persist the suite/value

#### Scenario: Boundary values 0.0 and 1.0 are accepted
- **WHEN** client submits `overallScoreThreshold` equal to `0.0` or `1.0`
- **THEN** system SHALL accept and persist the value

#### Scenario: Threshold is captured into the run snapshot at run start
- **WHEN** a run is started for a suite carrying `overallScoreThreshold`
- **THEN** the run's `SuiteSnapshotDto.overallScoreThreshold` SHALL equal the suite's current value at that moment, and subsequent edits to the suite's `overallScoreThreshold` SHALL NOT affect that run's already-computed or future `passed` values

### Requirement: Per-suite `testCaseOverallScore` on the suite API
The suite create and update request bodies SHALL accept an optional `testCaseOverallScore` field — a JSON object holding an `OverallScoreDefinition` shape, but restricted to `Mean` or `WeightedMean` only (a `CustomFunction` `testCaseOverallScore` SHALL be rejected with HTTP 400 `ValidationException`). When present, `testCaseOverallScore` SHALL be used instead of `overallScore` to drive per-test-case `score`/`passed` computation on a run's `EvalSummary` rows (see `eval-summary-scoring`); when absent, per-test-case scoring SHALL fall back to `overallScore` unless `overallScore` is a `CustomFunction` (in which case there is no effective per-test-case definition — see `eval-summary-scoring`). The system SHALL persist it verbatim to `test_suites.test_case_overall_score` (JSONB) and SHALL return it, as a JSON object, on the suite read (`GET`) and in create/update responses. When omitted or `null`, the column SHALL be left/stored as NULL. `testCaseOverallScore` SHALL affect suite validity only through score metric reference validation (see "Score metric reference validation"). `testCaseOverallScore` SHALL NOT affect Phase 3's run-level `overall` metric-score result, which SHALL always be computed from `overallScore` regardless of whether `testCaseOverallScore` is configured.
Status: **Implemented**

#### Scenario: Set testCaseOverallScore independently of overallScore
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a `testCaseOverallScore` object (Mean or WeightedMean) that differs from the suite's `overallScore`
- **THEN** system SHALL persist and return both fields independently, and a subsequent `GET /api/v1/test-suites/{id}` SHALL return the same value for each

#### Scenario: testCaseOverallScore rejects CustomFunction
- **WHEN** client attempts to create or update a suite with `testCaseOverallScore` set to a `CustomFunction` definition
- **THEN** the request SHALL fail with HTTP 400 and include a validation error message; the suite SHALL NOT be created or updated

#### Scenario: Omitted testCaseOverallScore leaves the column null
- **WHEN** client creates or updates a suite without a `testCaseOverallScore` field
- **THEN** system SHALL store `test_case_overall_score` as NULL and the suite response SHALL omit `testCaseOverallScore` (or return it as null)

#### Scenario: testCaseOverallScore does not affect suite validity
- **WHEN** client sets a `testCaseOverallScore` whose metric references all resolve, on an otherwise valid suite
- **THEN** the suite's `isValid` and `validationWarnings` SHALL be unchanged by the presence of `testCaseOverallScore`

#### Scenario: Clone inherits the source testCaseOverallScore
- **WHEN** a suite carrying a `testCaseOverallScore` is cloned
- **THEN** the cloned suite SHALL inherit the same `testCaseOverallScore` (as with `overallScore`)

#### Scenario: testCaseOverallScore does not affect the run-level overall aggregate
- **WHEN** a suite has both `overallScore` and `testCaseOverallScore` configured with different definitions
- **THEN** Phase 3's run-level `overall` metric-score result SHALL be computed from `overallScore` only, unaffected by `testCaseOverallScore`

### Requirement: Per-suite `testCaseFilter` on the suite API
The suite create and update request bodies SHALL accept an optional `testCaseFilter` field — a JSON
object holding a Structured Query DSL `filter` subtree that selects which of the bound dataset's test
cases the suite runs (see `suite-test-case-filter`). The system SHALL persist it verbatim to
`test_suites.test_case_filter` (JSONB) and SHALL return it, as a JSON object, on the suite read
(`GET`) and in create/update responses. When omitted or `null`, the column SHALL be stored as NULL,
meaning "no filter". Unlike `overallScore`, `testCaseFilter` SHALL be validated at write time against
the bound dataset's test-case schema: an unknown field, type mismatch, or malformed filter SHALL be
rejected with HTTP 400 `VALIDATION_ERROR`. A non-null `testCaseFilter` on a suite with no bound
dataset (`datasetId IS NULL`) SHALL be rejected with HTTP 400, because it cannot be validated or
applied. `testCaseFilter` SHALL NOT affect suite validity (`isValid`/`validationWarnings`); suite
validity remains configuration-only.
Status: **Implemented**

#### Scenario: Set testCaseFilter on update and read it back
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` for a dataset-bound suite with a
  `testCaseFilter` object referencing valid `data::<field>` fields of the dataset schema
- **THEN** system SHALL respond HTTP 200 with the updated suite whose `testCaseFilter` equals the
  submitted object, and a subsequent `GET /api/v1/test-suites/{id}` SHALL return the same object

#### Scenario: Invalid filter rejected at write time
- **WHEN** client submits a `testCaseFilter` that references a field not present in the bound
  dataset's test-case schema (or is otherwise not translatable)
- **THEN** system SHALL respond HTTP 400 `VALIDATION_ERROR` and SHALL NOT persist the filter

#### Scenario: Filter on unbound suite rejected
- **WHEN** client submits a non-null `testCaseFilter` for a suite whose `datasetId IS NULL`
- **THEN** system SHALL respond HTTP 400 `VALIDATION_ERROR`

#### Scenario: Omitted testCaseFilter leaves the column null
- **WHEN** client creates or updates a suite without a `testCaseFilter` field
- **THEN** system SHALL store `test_case_filter` as NULL and the suite response SHALL omit
  `testCaseFilter` (or return it as null)

#### Scenario: Clone inherits the source filter
- **WHEN** a suite carrying a `testCaseFilter` is cloned
- **THEN** the cloned suite SHALL inherit the same `testCaseFilter` (as with `overallScore`)

#### Scenario: testCaseFilter does not affect suite validity
- **WHEN** client sets a valid `testCaseFilter` on an otherwise valid suite
- **THEN** the suite's `isValid` and `validationWarnings` SHALL be unchanged

### Requirement: Request chain fields on the suite API
The suite create, update and read endpoints SHALL accept and return two additional optional fields: `additionalRequests` (a list of `RequestDefinitionDto`, never null in responses, defaulting to `[]` when omitted) and `requestName` (`String`, max 255, nullable — the label for the suite's own request). Both SHALL be persisted on `test_suites` as `additional_requests JSONB NOT NULL DEFAULT '[]'` and `request_name VARCHAR(255)` (nullable). `PUT` SHALL replace `additionalRequests` wholesale, consistent with the existing replace semantics for `responseColumns` and `inputBindings`. Suites created before this capability SHALL read back `additionalRequests: []` and `requestName: null` with no migration of existing rows.

Hard write-time validation for these fields SHALL be performed alongside the existing suite validation and SHALL reject with HTTP 400 (`VALIDATION_ERROR`): more than `RunnerValidationConstants.MAX_ADDITIONAL_REQUESTS` entries; a null element in `additionalRequests` (message naming the 0-based index); a response-column name duplicated anywhere across the chain; a chain-wide response-column union exceeding `RunnerValidationConstants.MAX_RESPONSE_COLUMNS`; a non-empty `additionalRequests` on a `suiteType = MCP_TOOL` suite; and, per additional request, the same body/schema/template checks already applied to the suite's own request.

The identical hard-validation rule set SHALL also gate the clone endpoint, evaluated against the effective post-override suite — see the `test-suite-clone` capability, which owns that requirement — so no configuration reachable by cloning is one that a `PUT` would reject.
Status: **Implemented**

#### Scenario: Create with a chain
- **WHEN** client calls `POST /api/v1/test-suites` with `requestName` and two `additionalRequests`
- **THEN** the system SHALL persist both fields and return them in the 201 response in the submitted order

#### Scenario: Update replaces the chain wholesale
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with a single-entry `additionalRequests` on a suite that had three
- **THEN** the stored chain SHALL be exactly the submitted single entry

#### Scenario: Update omitting the field clears it
- **WHEN** client calls `PUT /api/v1/test-suites/{id}` with `additionalRequests` omitted or null
- **THEN** the stored value SHALL be `[]`, matching the existing replace semantics of `responseColumns` / `inputBindings`

#### Scenario: Pre-existing suite reads back empty
- **WHEN** client calls `GET /api/v1/test-suites/{id}` for a suite created before this capability
- **THEN** the response SHALL include `additionalRequests: []` and `requestName: null`

#### Scenario: Chain fields appear on the list endpoint response items
- **WHEN** client calls `GET /api/v1/test-suites`
- **THEN** each item SHALL carry `additionalRequests` and `requestName` consistently with the other suite configuration fields

### Requirement: Per-request soft validation with indexed warning paths
Suite-level soft validation (`isValid` + `validationWarnings`) SHALL run the existing per-request checks — required `endpointRef` / `urlTemplate`, template variable extraction, binding validation against the dataset's `testCaseSchema`, file-reference ownership, content-type/multipart consistency, blacklisted headers, and (for requests whose `endpointRef.relativeUrlPattern` is exactly `/openai/v1/responses` or `/anthropic/v1/messages`) literal `model`-field consistency against the suite's `deploymentRef.id` — for **every** request in the chain, and SHALL aggregate all resulting warnings into the single suite-level `validationWarnings` list. A suite SHALL be `isValid = false` when any request in the chain produces a warning that affects validity.

For a request whose `endpointRef.relativeUrlPattern` is exactly `/openai/v1/responses` or `/anthropic/v1/messages` and whose JSON body is authored as plain `content`, fixed-path request-model validation SHALL require `content.model` to be a string literal, contain no substring matching the `${{...}}` placeholder grammar, and exactly equal the suite's `deploymentRef.id`. A missing, null, non-string, placeholder-containing, or mismatched value SHALL add a `REQUEST_BODY_VALIDATION_ERROR` warning and make the suite invalid. This remains soft validation: create and update SHALL persist the invalid suite rather than reject the operation. A `jsonataContent` body SHALL skip this static model check while retaining the existing JSONata syntax validation.

Warning paths for the suite's own request SHALL remain byte-identical to today's values (e.g. `$.urlTemplate`, `$.requestTemplate.body`, `$.requestTemplate.headers`, `$.endpointRef`, `$.inputBindings`) so existing clients and stored `validation_warnings` blobs stay valid. Warnings for additional requests SHALL carry an indexed path rooted at the list element — `$.additionalRequests[i].requestTemplate.urlTemplate`, `$.additionalRequests[i].requestTemplate.body`, `$.additionalRequests[i].requestTemplate.headers`, `$.additionalRequests[i].endpointRef`, `$.additionalRequests[i].inputBindings` — where `i` is the 0-based index within `additionalRequests`. The configured maximum-warnings cap SHALL apply to the aggregated chain-wide list.

Both the DTO-based and the entity-based validation entry points SHALL iterate the chain, so manual revalidation and dataset-schema-change revalidation produce the same warnings as create/update.
Status: **Implemented**

#### Scenario: Additional request warning carries an indexed path
- **WHEN** the second entry of `additionalRequests` binds a template variable to a dataset field that does not exist
- **THEN** the suite SHALL carry a warning whose path is `$.additionalRequests[1].inputBindings` and SHALL be `isValid = false`

#### Scenario: Request #0 warning paths are unchanged
- **WHEN** the suite's own `requestTemplate` has no `urlTemplate`
- **THEN** the warning path SHALL still be `$.urlTemplate`, unchanged from before this capability

#### Scenario: Warnings from several requests aggregate
- **WHEN** both the suite's own request and one additional request have unresolvable bindings
- **THEN** `validationWarnings` SHALL contain warnings for both, distinguishable by path

#### Scenario: Revalidation after a dataset schema change covers the chain
- **WHEN** the bound dataset's `testCaseSchema` drops a field referenced only by an additional request's bindings
- **THEN** revalidation SHALL mark the suite invalid with a warning at `$.additionalRequests[i].inputBindings`

#### Scenario: A valid chain stays valid
- **WHEN** every request in the chain resolves all bindings against the dataset schema and has a complete template
- **THEN** the suite SHALL be `isValid = true` with no chain-related warnings

#### Scenario: Anthropic Messages model field mismatch produces a warning
- **WHEN** a request's `endpointRef.relativeUrlPattern` is `/anthropic/v1/messages` and its JSON body is a literal `content` template whose `model` field is a `String` that does not equal the suite's `deploymentRef.id`
- **THEN** a warning SHALL be added at the request's body path (`$.requestTemplate.body` for the suite's own request, or `$.additionalRequests[i].requestTemplate.body` for an additional request), and the suite SHALL be `isValid = false`
- **AND** the create/update operation SHALL still persist the suite rather than be rejected

#### Scenario: Matching literal model is valid
- **WHEN** a canonical fixed-path request has plain JSON `content.model` equal to `deploymentRef.id`
- **THEN** static model validation SHALL add no warning

#### Scenario: Invalid plain model shapes make the suite invalid
- **WHEN** a canonical fixed-path request's plain JSON `content.model` is missing, JSON null, non-string, contains a substring matching the `${{...}}` placeholder grammar, or differs from `deploymentRef.id`
- **THEN** a `REQUEST_BODY_VALIDATION_ERROR` warning SHALL be added at that request's body path (`$.requestTemplate.body` for the suite's own request, or `$.additionalRequests[i].requestTemplate.body` for an additional request) and the suite SHALL be `isValid=false`
- **AND** the create/update operation SHALL still persist the suite rather than be rejected

#### Scenario: Anthropic Messages model field that cannot be statically checked is skipped
- **WHEN** a canonical fixed-path request's body uses `jsonataContent` instead of a plain `content` map (JSONata model validation is deferred to run time)
- **THEN** static model validation SHALL add no model warning regardless of the expression's eventual `model` value
- **AND** the existing write-time JSONata syntax validation SHALL still apply
- **BUT** a missing, null, non-string, or `${{...}}`-placeholder `model` in a plain `content` body SHALL NOT be skipped — it produces the `REQUEST_BODY_VALIDATION_ERROR` warning described above, superseding the earlier no-op degradation

#### Scenario: A non-Anthropic request's literal model-like field is not checked
- **WHEN** a request's `endpointRef.relativeUrlPattern` is neither exactly `/openai/v1/responses` nor exactly `/anthropic/v1/messages` (e.g. `/chat/completions`, a subresource of the Responses path, or a case variant) and its literal body happens to contain a `model` field differing from `deploymentRef.id`
- **THEN** no warning SHALL be added for this check — exact endpoint matching limits the rule to the two canonical model-selecting paths
- **AND** `/openai/v1/responses` SHALL receive the same check as `/anthropic/v1/messages`, superseding the earlier Anthropic-only scoping

#### Scenario: Additional request uses indexed warning path
- **WHEN** `additionalRequests[i]` targets a canonical fixed-path API and has an invalid plain `model`
- **THEN** its warning path SHALL be `$.additionalRequests[i].requestTemplate.body`
- **AND** validation of other requests in the chain SHALL remain independent

### Requirement: Route reference on ROUTE suites
A `ROUTE` suite SHALL carry a `routesRef` object `{ "name": "<canonical route identity>" }` identifying the global DIAL Core Route it targets. `test_suites` SHALL have a nullable `routes_ref JSONB` column (no default, no index) that stores it, added by a Flyway migration; existing rows SHALL read back `routesRef: null`. `routesRef` SHALL be accepted on `POST /api/v1/test-suites` and `PUT /api/v1/test-suites/{id}` and returned on `GET /api/v1/test-suites/{id}`, on list items and (for ROUTE runs) on the run's suite snapshot.

`routesRef.name` SHALL be validated at the API boundary: not blank, at most 255 characters, and matching `^routes/platform/[A-Za-z0-9._%:@\[\]()-]+$`. A violation SHALL be rejected with HTTP 400 `VALIDATION_ERROR`; for a pattern violation the message SHALL contain `Field [routesRef.name]: Name must be a canonical DIAL Core Route identity: routes/platform/<name>`.

`routesRef` is **metadata only**: it identifies the route for display, filtering (Query DSL `routes_ref::name`) and future lookup. It SHALL NOT be used to build the invocation URL, and the system SHALL NOT verify that the named route exists in DIAL Core. The invocation path of a ROUTE suite is its resolved `requestTemplate.urlTemplate` (see `eval-execution-engine`).
Status: **Implemented**

#### Scenario: routesRef is persisted and returned
- **WHEN** client creates a ROUTE suite with `routesRef.name = "routes/platform/validate-route"` and then calls `GET /api/v1/test-suites/{id}`
- **THEN** the create response and the GET response SHALL both carry `routesRef` equal to `{ "name": "routes/platform/validate-route" }`

#### Scenario: Non-canonical name is rejected
- **WHEN** client submits a ROUTE suite whose `routesRef.name` does not match the canonical pattern (e.g. `validate-route` or `routes/other/x`)
- **THEN** the system SHALL respond HTTP 400 `VALIDATION_ERROR` whose message contains `Field [routesRef.name]: Name must be a canonical DIAL Core Route identity: routes/platform/<name>`

#### Scenario: Over-long name is rejected
- **WHEN** client submits a ROUTE suite whose `routesRef.name` is longer than 255 characters
- **THEN** the system SHALL respond HTTP 400 `VALIDATION_ERROR`

#### Scenario: Blank name is rejected
- **WHEN** client submits a ROUTE suite whose `routesRef.name` is empty or whitespace
- **THEN** the system SHALL respond HTTP 400 `VALIDATION_ERROR`

#### Scenario: Existing suites have no routesRef
- **WHEN** the migration adding `routes_ref` runs on a database with existing suites
- **THEN** every existing suite SHALL have `routes_ref IS NULL` and read back `routesRef: null`

#### Scenario: routesRef does not influence the invocation URL
- **WHEN** a ROUTE suite's `routesRef.name` is changed without changing its `requestTemplate.urlTemplate`
- **THEN** the path DIAL Core receives for a run or try-it-out of that suite SHALL be unchanged

### Requirement: Suite metric set attachment and score resolution
A suite SHALL expose `metricSetIds` in `TestSuiteResponseDto` (attached set ids, possibly empty). `metric::<name>::<field>` references in `overallScore` and `testCaseOverallScore` SHALL resolve against the union of metric names of the attached sets; unresolved references SHALL remain `UNRESOLVED_REFERENCE` warnings that make the suite invalid. A run SHALL execute the enabled and valid metrics of all attached sets. Deleting a suite SHALL remove its link rows and its PRIVATE sets in the same transaction and SHALL leave PUBLIC sets untouched. Attachment is managed through `PUT /api/v1/test-suites/{id}/metric-sets` (see `metric-sets`).
Status: **Implemented**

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

### Requirement: Score metric reference validation
Suite configuration validation SHALL check the metric references in `overallScore` and `testCaseOverallScore` against the names of the metric definitions of the Metric Sets attached to the suite (the union; exact, case-sensitive; disabled and invalid definitions count as present). Findings SHALL be reported as suite `validationWarnings` and SHALL make `isValid = false`; they SHALL NOT cause HTTP 400.

- `weighted_mean`: every `weights[i].metricName` without a matching definition SHALL produce an `UNRESOLVED_REFERENCE` warning with `fieldName` = the metric name and `path` = `$.<overallScore|testCaseOverallScore>.weights[i].metricName`.
- `custom_function` in `overallScore`: the only supported shape is an expression with exactly one select item whose expression is `roc_auc(field, field)`. Each argument whose name starts with `metric::` names the TSMD as the text after `metric::` up to the last `::` (or the whole remainder when there is no further `::`); a TSMD name without a matching definition SHALL produce an `UNRESOLVED_REFERENCE` warning with `fieldName` = that name and `path` = `$.overallScore.expression.select[0].expr.args[i].name`. Other arguments (e.g. `data::`, `metricInfo::`) and the filter SHALL be ignored.
- Any other `custom_function` expression, and a stored `overallScore` that cannot be read as a score definition, SHALL produce one `UNSUPPORTED_SCORE_FUNCTION` warning with `path` = `$.overallScore.expression`. Validation SHALL NOT fail because of score content.
- `mean`, absent definitions, a (legacy) `custom_function` stored in `testCaseOverallScore`, and a stored `testCaseOverallScore` that cannot be read SHALL produce no warnings.

Score-reference warnings are those whose `path` starts with `$.overallScore.` or `$.testCaseOverallScore.`. They SHALL be recomputed whenever suite validation runs (create, update, clone, dataset revalidation) and on metric definition create/update/delete (see `test-suite-metric-definitions`). On clone they SHALL be computed against the metric definition names of the Metric Sets the clone is attached to.

Status: **Implemented**

#### Scenario: Weighted mean references a missing metric
- **WHEN** a suite with no metric definition named `Accuracy` is created with `overallScore = weighted_mean` containing `metricName = "Accuracy"` at index 0
- **THEN** the response SHALL have `valid = false` and a warning `{code: UNRESOLVED_REFERENCE, fieldName: "Accuracy", path: "$.overallScore.weights[0].metricName"}`

#### Scenario: Weighted mean in testCaseOverallScore references a missing metric
- **WHEN** a suite's `testCaseOverallScore` is `weighted_mean` with an unmatched `metricName` at index 1
- **THEN** the suite SHALL carry an `UNRESOLVED_REFERENCE` warning at `$.testCaseOverallScore.weights[1].metricName`

#### Scenario: Name match is case-sensitive
- **WHEN** the suite has a metric definition `accuracy` and the score references `Accuracy`
- **THEN** an `UNRESOLVED_REFERENCE` warning SHALL be produced

#### Scenario: Disabled metric definition counts as present
- **WHEN** the referenced metric definition exists but is disabled or invalid
- **THEN** no score-reference warning SHALL be produced for it

#### Scenario: roc_auc references a missing metric
- **WHEN** `overallScore` is `custom_function` `roc_auc(data::label, metric::Classifier::probability)` and the suite has no `Classifier` metric definition
- **THEN** the suite SHALL carry an `UNRESOLVED_REFERENCE` warning with `fieldName = "Classifier"` at `$.overallScore.expression.select[0].expr.args[1].name`, and no warning for `data::label`

#### Scenario: Unsupported custom function
- **WHEN** `overallScore` is a `custom_function` whose single select is `avg(metric::Relevancy::score)`, or that has more than one select item
- **THEN** the request SHALL succeed and the suite SHALL carry one `UNSUPPORTED_SCORE_FUNCTION` warning at `$.overallScore.expression` with `valid = false`

#### Scenario: All references resolved
- **WHEN** every score reference matches a suite metric definition and the rest of the configuration is valid
- **THEN** the suite SHALL be `valid = true` with no score-reference warnings

#### Scenario: metric:: argument without output field
- **WHEN** a `roc_auc` argument is named `metric::Classifier` and the suite has no `Classifier` metric definition
- **THEN** the suite SHALL carry an `UNRESOLVED_REFERENCE` warning with `fieldName = "Classifier"`

#### Scenario: Clone validates against copied metric definitions
- **WHEN** a suite whose score references only its own metric definitions is cloned
- **THEN** the clone response and a subsequent GET SHALL NOT carry score-reference warnings

## Implementation Notes

- [TestSuiteController.java](../../../src/main/java/com/epam/aidial/evaluation/web/controller/TestSuiteController.java), [TestSuiteService.java](../../../src/main/java/com/epam/aidial/evaluation/service/domain/TestSuiteService.java) and [AuthorResolver.java](../../../src/main/java/com/epam/aidial/evaluation/service/domain/AuthorResolver.java): optional dataset binding, PUT updates, visibility-conditional deletion with analytics tombstones, and current attribution rules.

- ROUTE persistence and mapping use `TestSuite`, `TestSuiteRecordMapper`, `PostgresTestSuiteRepository`, `JsonbMapper`, and `TestSuiteMapper`; `RouteReferenceDto` owns API-boundary canonical-name validation.
- `TestSuiteRequestValidator` enforces ROUTE type-specific fields; `SuiteValidationService` reuses the HTTP soft-validation path while skipping deployment-model checks when no `deploymentRef` exists.
- REST API: `com.epam.aidial.evaluation.web.controller.TestSuiteController`
- Service: `com.epam.aidial.evaluation.service.domain.TestSuiteService`
- Repository: `com.epam.aidial.evaluation.data.db.repository.PostgresTestSuiteRepository`
- DB migrations: `V1.1__InitTestSuitesTable.sql`, `V1.2__TestSuiteAggregateTables.sql` (deployment_ref, endpoint_ref, test_cases_definition, version; test_cases, revalidation_tasks).
- Flyway migration: `V1.14__AddMcpFieldsToTestSuites.sql` — adds `suite_type`, `mcp_deployment_ref`, `tool_ref`, `argument_template` columns
- Modified model: `TestSuite` — add `suiteType`, `mcpDeploymentRef`, `toolRef`, `argumentTemplate` fields
- Modified DTOs: `TestSuiteRequestDto`, `TestSuiteResponseDto` — add new fields with type-specific validation
- Modified mapper: `TestSuiteMapper` — map new fields
- Modified repository: `PostgresTestSuiteRepository` — include new columns in SELECT/INSERT/UPDATE
- Modified service: `TestSuiteService` — type-specific validation and field handling
- Removed field: `disabledTestCaseIds` is gone from `TestSuiteRequestDto`, `runner/dto/TestSuiteResponseDto`, `data/db/model/TestSuite`, every mapping site in `TestSuiteMapper` (`serializeDisabledIds` / `deserializeDisabledIds` / `remapDisabledIds` deleted), and `ValidationConstants.MAX_DISABLED_TC_IDS`. The `test_suites.disabled_test_case_ids` column is intentionally retained but unread and unwritten — `TestSuiteRecordMapper` no longer maps it and `PostgresTestSuiteRepository` no longer sets it, so inserts fall back to the column's `DEFAULT '[]'::jsonb`. Dropping the column is a follow-up change.
- FilterWhitelists: `TEST_SUITES` — `suiteType` (EQ, IN), `id` (EQ, IN), `description` (CO), `updatedAt` (GT, GTE, LT, LTE), plus existing `name`, `createdBy`, `createdAt`
- `overallScore` (per-suite): DTO fields `TestSuiteRequestDto.overallScore` / `TestSuiteResponseDto.overallScore` (`Map<String, Object>`), per the JSONB-as-object convention. Conversion via `JsonbMapper.mapOverallScore(Map)` (write) / `mapOverallScore(String)` (read). Mapping in `TestSuiteMapper` `toEntity` / `update` / `toDto` (clone already preserves it via `toCloneEntity`). Column pre-exists: `V1.23__AddOverallScoreToTestSuites.sql` (no new migration).
- `testCaseFilter` (per-suite): DTO fields `TestSuiteRequestDto.testCaseFilter` / `TestSuiteResponseDto.testCaseFilter` (`Map<String, Object>`), per the JSONB-as-object convention; conversion via `JsonbMapper.mapTestCaseFilter`. Mapping in `TestSuiteMapper` `toEntity` / `update` / `toDto` / `toRequestDto` / `toCloneEntity`. New column: `V1.24__AddTestCaseFilterToTestSuites.sql` (`test_case_filter JSONB`), then `./gradlew generateJooq`. Write-time validation delegates to `RunnableTestCaseSelector.validateFilter(datasetId, filterJson)` from `TestSuiteService` (see `suite-test-case-filter`).
- `overallScoreThreshold` (per-suite): DTO fields `TestSuiteRequestDto.overallScoreThreshold` / `TestSuiteResponseDto.overallScoreThreshold` (`Double`) — a plain scalar column, not JSONB (unlike `overallScore`/`testCaseFilter`), mapped directly with no `JsonbMapper` conversion. Model field: `TestSuite.overallScoreThreshold` (`Double`). Mapping in `TestSuiteMapper` `toEntity` / `update` / `toDto` / `toRequestDto` / `toCloneEntity`; record mapping in `TestSuiteRecordMapper`. Repository: `PostgresTestSuiteRepository` sets `TEST_SUITES.OVERALL_SCORE_THRESHOLD` alongside `TEST_SUITES.OVERALL_SCORE` in the create, update, and clone-create statements. New column: `V1.25__AddOverallScoreThresholdToTestSuites.sql` (`overall_score_threshold DOUBLE PRECISION`), then `./gradlew generateJooq`. Range validation via `@DecimalMin`/`@DecimalMax` on `TestSuiteRequestDto.overallScoreThreshold`, with bound literals and message in `ValidationConstants` (`MIN_OVERALL_SCORE_THRESHOLD` = `"0.0"`, `MAX_OVERALL_SCORE_THRESHOLD` = `"1.0"`, `OVERALL_SCORE_THRESHOLD_RANGE_MESSAGE`).
- Now captured into `SuiteSnapshotDto.overallScoreThreshold` by `SuiteSnapshotBuilder` at run-start (see `suite-run-snapshot`) and used to derive each row's `passed` (see `eval-summary-scoring`). The suite's *live* threshold remains editable independently of any already-started run.
- `testCaseOverallScore` (per-suite): DTO field `TestSuiteRequestDto.testCaseOverallScore` (`OverallScoreDefinition`, `@Valid`, no `example`/response-DTO split noted beyond the discriminated-type shape shared with `overallScore`), per the JSONB-as-object convention; conversion via `JsonbMapper.mapTestCaseOverallScore(OverallScoreDefinition)` (write) / `mapTestCaseOverallScore(String)` (read). Mapping in `TestSuiteMapper` `toEntity` / `toDto` / `toRequestDto` / `toCloneEntity` (raw JSONB string copied verbatim, same as `overallScore`). Model field: `TestSuite.testCaseOverallScore` (`String`, raw JSON); record mapping in `TestSuiteRecordMapper`. New column: `V1.31__AddTestCaseOverallScoreToTestSuites.sql` (`test_case_overall_score JSONB`), then `./gradlew generateJooq`. Not referenced anywhere in `SuiteValidationService` — exempt from `isValid`/`validationWarnings` exactly like `overallScore`.
- Now captured into `SuiteSnapshotDto.testCaseOverallScore` by `SuiteSnapshotBuilder` at run-start (see `suite-run-snapshot`); `TestSuiteEvaluationJob.buildMetricEvaluationContext` resolves the fallback once, per run, before Phase 2 starts: `snapshot.getTestCaseOverallScore() != null ? ... : snapshot.getOverallScore()`. Phase 3's `MetricScoreComputationContext` always uses `snapshot.getOverallScore()` directly — the fallback is a Phase-2-only concern (see `eval-summary-scoring`).
- Fixed-path request-model validation: `SuiteValidationService.validateFixedPathRequestModel` delegates to `RequestModelValidator` (`evaluation-runner-core`, `com.epam.aidial.evaluation.runner.service`) for requests whose `endpointRef.relativeUrlPattern` is exactly `ModelSelectingEndpointPaths.OPENAI_RESPONSES` or `ANTHROPIC_MESSAGES` and whose body is a plain `JsonRequestBodyDto.content`; failures become `ValidationWarningCode.REQUEST_BODY_VALIDATION_ERROR` warnings. `jsonataContent` bodies are deferred to the run-time check in `TurnLoopExecutor` (see `request-template`).
- Validator: `service.domain.ScoreReferenceValidator`; wired into `SuiteValidationService` (clone passes the source suite's metric names).

- Metric Set attachment: `TestSuiteController.replaceMetricSets` / `detachMetricSet` → `TestSuiteService` → `MetricSetService.replaceAttachedPublicSets` / `MetricSetCloneService.detach`; `TestSuiteResponseDto.metricSetIds` is filled from `MetricSetQueryService` (see the `metric-sets` spec).

## Open Questions / TODO
- Add explicit validation rules for `name`/`description` in DTOs (current behavior depends on DTO constraints).
