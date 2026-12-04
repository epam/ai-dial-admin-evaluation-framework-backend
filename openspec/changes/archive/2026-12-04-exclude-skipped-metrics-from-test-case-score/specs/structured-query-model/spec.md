## ADDED Requirements

### Requirement: `nullif` function in the supported function catalog
The supported function catalog SHALL include `nullif(a, b)` (arithmetic/null-handling, exactly 2 arguments, numeric): it SHALL return SQL `NULL` when `a = b`, otherwise `a`, and SHALL be rejected with a validation error (HTTP 400) when called with any other arity.
Status: **Implemented**

#### Scenario: nullif renders as NULLIF
- **WHEN** a query calls `nullif(count(col), 0)`
- **THEN** the query translates to a SQL `NULLIF` over the two arguments

#### Scenario: nullif rejects a wrong arity
- **WHEN** a query calls `nullif` with one argument
- **THEN** the system rejects it with a validation error stating the function expects exactly two arguments

Implementation notes: `BuiltInQueryFunctions.nullifFunction`.
