Add minimal Metric Sets support to the admin UI. Base URL: /api/v1. Keep it simple: no set clone, no visibility transitions, no publish flow.

Concept: a Metric Set is a named, shareable group of metric definitions. A test suite can attach many sets. The existing suite endpoint `/test-suites/{id}/metric-definitions` still works and now returns the union of the metrics from all attached sets. Each metric has a new `metricSetId` field.

## 1. Create a set

POST /metric-sets
Body: { "name": "...", "description": "...", "visibility": "PUBLIC" }

- Always send PUBLIC from the new "Create metric set" screen. PRIVATE needs `bindToSuiteId` and is created implicitly by the backend, so the UI doesn't need it.
- Returns 201 with { id, name, description, visibility, version, createdBy, createdAt, updatedAt } and an ETag header.
- 409 means the name is already taken (PUBLIC names are unique, case-insensitive).

## 2. Add a metric to a set

POST /metric-sets/{metricSetId}/metric-definitions

- Use the same body and form as the existing suite metric-definition create. `metricDeclarationVersionId` is required.
- Related endpoints: GET (list, paginated) /metric-sets/{id}/metric-definitions, GET/PUT/DELETE /metric-sets/{id}/metric-definitions/{defId}.
- 409 `METRIC_NAME_COLLISION` means another set attached to one of the suites using this set already has that metric name. The message names the suites.
- 409 `METRIC_SET_METRIC_IN_USE` means a suite's overall score references the metric, so it can't be renamed or deleted. Show the error message.
- 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET` means a constant binding points to an EF-managed file (`@ef/suites/...` or `@ef/datasets/...`), which a shared set can't use. Show the error message; a `public/...` file works.
- Every create/update/delete returns the set's new version in the `ETag` header. Optionally send `If-Match: <version>` (from the set's ETag or the previous write's ETag); 409 `VERSION_CONFLICT` then means someone else changed the set, so refetch it.

## 3. Attach sets to a test suite

PUT /test-suites/{suiteId}/metric-sets
Body: { "metricSetIds": ["<uuid>", ...] }

- This replaces the full list of attached PUBLIC sets, so send every set that should stay attached. Max 20.
- Returns the updated suite (with ETag). The suite response now has `metricSetIds`.
- A change bumps the suite's `version`, so use the returned ETag for the next suite PUT. Optionally send `If-Match: <suite version>`. 409 `VERSION_CONFLICT` means the suite changed meanwhile (this can also happen without If-Match when two replaces overlap); refetch and retry.
- 409 `METRIC_NAME_COLLISION` means two of the selected sets share a metric name.
- Add a multi-select "Metric sets" field to the suite edit page. Fill the options from GET /metric-sets.

## 4. Detach sets from a test suite

There are two kinds of detach:

a) Remove (unattach). Call the same PUT /test-suites/{suiteId}/metric-sets, sending the attached ids minus the one to remove.
   - The set itself is unchanged and other suites keep using it.
   - Add a "Remove" action on each attached set in the suite page.

b) Detach as a copy. POST /test-suites/{suiteId}/metric-sets/{metricSetId}/detach (no body).
   - The suite gets its own private copy of the set's metrics, then the PUBLIC set is unattached from this suite. Other suites keep the shared set.
   - Returns the updated suite (with the new `metricSetIds` and a bumped `version`/ETag).
   - 409 `INVALID_OPERATION` means the set is not attached to this suite or is not PUBLIC.
   - 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET` means a metric references another suite's or a dataset's file.
   - 409 `METRIC_NAME_COLLISION` means a metric name clashes with the suite's other sets.
   - Add a "Detach as copy" action next to "Remove", with a confirm dialog: "The suite gets its own editable copy of these metrics. The shared set stays unchanged."
   - After either action, refetch the suite and its metric definitions.

## 5. See metric sets

- List: GET /metric-sets?page=&size=&sort=&filter=&includeTotalCount=true. This returns PUBLIC sets only, as a standard page response. Add a "Metric Sets" list page with name, description, and updatedAt.
- Details: GET /metric-sets/{id}. Show the set and its metrics (from the metric-definitions list). Also show "Used by suites" from GET /metric-sets/{id}/test-suites, which returns [{id, name, description}].
- Edit and delete:
  - PUT /metric-sets/{id} needs an `If-Match: <version>` header, taken from the ETag or the `version` field.
  - DELETE /metric-sets/{id} returns 409 if any suite uses the set, so show "Detach it from suites first".
- On the suite page, show the attached sets with `metricSetIds` and the metrics with `metricSetId`.

Use the existing list, form and error-toast patterns. Check /v3/api-docs or Swagger UI for the exact DTO fields.
