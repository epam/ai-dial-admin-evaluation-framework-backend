# Configuration

This document is the operator-facing reference for every configurable property of the AI DIAL Admin Evaluation Framework Backend. Every property table in this document uses the same six-column schema — `Property | Environment Variable | Default | Required | Applied when | Description` — and every `Required` value is drawn from a fixed four-term vocabulary (`Yes`, `No`, `Conditional`, `Recommended`).

## Table of Contents

1. [Overview](#1-overview)
2. [Spring Framework Configuration](#2-spring-framework-configuration)
   - [Server](#21-server)
   - [Actuator](#22-actuator)
   - [OpenAPI](#23-openapi)
   - [Logging](#24-logging)
   - [Threading](#25-threading)
   - [MCP Server (inbound)](#26-mcp-server-inbound)
3. [Security](#3-security)
   - [Mode](#31-mode)
   - [Identity Providers](#32-identity-providers)
   - [JWT Claim Resolution](#33-jwt-claim-resolution)
   - [DIAL API-Key Authentication](#34-dial-api-key-authentication)
   - [DIAL Application Mode](#35-dial-application-mode)
4. [Data Layer](#4-data-layer)
   - [Meta Datasource](#41-meta-datasource)
   - [Analytics Datasource](#42-analytics-datasource)
   - [Azure AD Authentication](#43-azure-ad-authentication)
   - [Flyway](#44-flyway)
   - [Datasource Validation](#45-datasource-validation)
5. [DIAL Integration](#5-dial-integration)
   - [DIAL Core Client](#51-dial-core-client)
   - [DIAL API Key](#52-dial-api-key)
   - [DIAL File Storage](#53-dial-file-storage)
   - [DIAL MCP Client](#54-dial-mcp-client)
   - [DIAL ADAS Client](#55-dial-adas-client)
   - [DIAL ADAS Client — Query Result Extension](#56-dial-adas-client--query-result-extension)
   - [DIAL Scheduler](#57-dial-scheduler-scheduled-suite-runs)
   - [DIAL Application Route Registration](#58-dial-application-route-registration)
6. [Evaluation Engine](#6-evaluation-engine)
   - [Test Suite Run — SSE](#61-test-suite-run--sse)
   - [Test Suite Run — Execution Settings](#62-test-suite-run--execution-settings)
   - [Test Suite Run — Retry Settings](#63-test-suite-run--retry-settings)
   - [Test Suite Run — Run Config](#64-test-suite-run--run-config)
   - [Test Suite Run — Concurrency Limits](#65-test-suite-run--concurrency-limits)
   - [Test Suite Run — Run Inputs](#66-test-suite-run--run-inputs)
   - [Analytics Results Batch Write](#67-analytics-results-batch-write)
   - [Analytics Eval Summaries Batch Write](#68-analytics-eval-summaries-batch-write)
   - [Metric Providers](#69-metric-providers)
   - [Metric Evaluation](#610-metric-evaluation)
   - [SSE Event Processing](#611-sse-event-processing)
   - [Analytics Run Comparison](#612-analytics-run-comparison)
   - [JSONata Evaluation](#613-jsonata-evaluation)
7. [Data Management](#7-data-management)
   - [Pagination](#71-pagination)
   - [CSV Export](#72-csv-export)
   - [CSV Import](#73-csv-import)
   - [Validation](#74-validation)
   - [Test Case Batch](#75-test-case-batch)
8. [Observability](#8-observability)
   - [Grafana Integration](#81-grafana-integration)
   - [OpenTelemetry](#82-opentelemetry)
9. [Notes](#9-notes)

---

## 1. Overview

### Configuration precedence

Spring Boot resolves each property in this order, first match wins:

1. **Environment variables** — convert the property key to uppercase and replace `.` and `-` with `_`. Example: `postgres.meta.datasource.url` → `POSTGRES_META_DATASOURCE_URL`, `dial.file-storage.bucket-alias` → `DIAL_FILE_STORAGE_BUCKET_ALIAS`.
2. **Values in `application.yml`** (including profile-specific overrides such as `application-dev.yml`).
3. **Defaults declared in `application.yml`** via `${ENV_NAME:default}` expressions.

The `Environment Variable` column below records either the trivial uppercase-dot-to-underscore conversion or the deliberately aliased name the application binds to (e.g. `dial.api-key` → `DIAL_EF_API_KEY`).

### Startup validation

Every `@ConfigurationProperties` class is validated at startup using Bean Validation annotations (`@NotNull`, `@NotBlank`, `@Min`, `@Max`, `@Valid`, …). Invalid values cause the application to fail fast with a clear error message — an operator sees the misconfiguration at boot, not in production traffic.

### Governance

The structure of this document — the six-column schema, the four-term `Required` vocabulary, and the nine top-level groups — is codified in the `configuration-docs` spec: [`openspec/specs/configuration-docs/spec.md`](../openspec/specs/configuration-docs/spec.md). Every new configuration property must update this document with a compliant row in the same PR.

---

## 2. Spring Framework Configuration

`application.yml` also sets a few Spring internals that are wiring decisions, not operator tunables, and are intentionally not listed as rows: `spring.main.allow-bean-definition-overriding=true`, `spring.autoconfigure.exclude` (Boot's jOOQ auto-config; DSLContexts are built per datasource) and `spring.flyway.enabled=false` (see [4.4 Flyway](#44-flyway)). Do not override them.

### 2.1 Server

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `server.port` | `SERVER_PORT` | `8080` | No | - | HTTP port the application listens on. |
| `server.tomcat.accesslog.enabled` | `SERVER_TOMCAT_ACCESSLOG_ENABLED` | `true` | No | - | Enables Tomcat access logging. |
| `server.tomcat.accesslog.pattern` | `SERVER_TOMCAT_ACCESSLOG_PATTERN` | `%{X-Correlation-Id}i %h %l %u %t "%r" %s %b %D` | No | `server.tomcat.accesslog.enabled=true` | Tomcat access log format. Correlation ID is captured first for log correlation with application logs. |
| `server.tomcat.max-http-post-size` | `SERVER_TOMCAT_MAX_HTTP_POST_SIZE` | `10485760` | No | - | Tomcat-level cap on POST body size in bytes (10 MB). Also enforced by application-level `analytics.*.batch.max-request-size-bytes`. |

### 2.2 Actuator

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `management.server.port` | `MANAGEMENT_SERVER_PORT` | `9464` | No | - | Separate HTTP port serving the Actuator endpoints. Actuator is not reachable on `server.port`. Must differ from `server.port`: the Prometheus endpoint requires no authentication, so sharing the port would publish metrics on the application port. |
| `management.endpoints.web.exposure.include` | `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE` | `prometheus` | No | - | Comma-separated list of Spring Boot Actuator endpoints exposed over HTTP. With `config.rest.security.mode=oidc`, only `prometheus` is reachable; any other endpoint added here is still denied. |
| `management.endpoint.health.show-details` | `MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS` | `when_authorized` | No | see description | Visibility of detailed health data (`never`, `when_authorized`, `always`). Applies only when `management.endpoints.web.exposure.include` contains `health`. |
| `management.health.db.enabled` | `MANAGEMENT_HEALTH_DB_ENABLED` | `true` | No | - | Enables the datasource health indicators (`database`, `analyticsDatabase`). |
| `management.health.group.readiness.include` | `MANAGEMENT_HEALTH_GROUP_READINESS_INCLUDE` | `dialFileStorage,database,analyticsDatabase` | No | see description | Health indicators that make up the `readiness` group (`/actuator/health/readiness`). Applies only when `management.endpoints.web.exposure.include` contains `health`. |

**Available endpoints** (on `management.server.port`): `GET /actuator/prometheus` only, without authentication in every security mode — restrict network access to the port to the Prometheus scraper. For liveness/readiness probes use `/api/v1/health/live` and `/api/v1/health/ready` on `server.port`. `health` (including the `readiness` group with the `dialFileStorage`, `database`, `analyticsDatabase` indicators), `info` and `metrics` are not exposed by default and can be opted in only with `config.rest.security.mode=none`.

### 2.3 OpenAPI

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `springdoc.api-docs.enabled` | `SPRINGDOC_API_DOCS_ENABLED` | `true` | No | - | Enables OpenAPI document generation. |
| `springdoc.api-docs.path` | `SPRINGDOC_API_DOCS_PATH` | `/v3/api-docs` | No | - | HTTP path serving the generated OpenAPI document. |
| `springdoc.default-produces-media-type` | `SPRINGDOC_DEFAULT_PRODUCES_MEDIA_TYPE` | `application/json` | No | - | Media type documented for responses that declare none (including exception-handler error responses). Affects the generated document only, not runtime content negotiation; lets `OpenApiExampleCustomizer` attach response examples. |
| `springdoc.swagger-ui.enabled` | `SPRINGDOC_SWAGGER_UI_ENABLED` | `true` | No | - | Enables the Swagger UI console. |
| `springdoc.swagger-ui.path` | `SPRINGDOC_SWAGGER_UI_PATH` | `/swagger-ui.html` | No | - | HTTP path where Swagger UI is served. |

Swagger UI is available at `http://<host>:<server.port>/swagger-ui.html` when enabled.

### 2.4 Logging

#### 2.4.1 General

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `logging.level.root` | `LOGGING_LEVEL_ROOT` | `INFO` | No | - | Root logger level. |
| `logging.level.com.epam.aidial` | `LOGGING_LEVEL_COM_EPAM_AIDIAL` | `INFO` | No | - | Application package logger level. Profile `dev` raises this to `TRACE`. |
| `logging.request-response.enabled` | `LOGGING_REQUEST_RESPONSE_ENABLED` | `false` | No | - | When `true`, every HTTP request/response is logged with body. Profile `dev` enables this by default. |

#### 2.4.2 Dynamic Log Level

The application can adjust log levels at runtime by re-reading a JSON file on disk — no restart required.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `logger.configuration.interval` | `LOGGER_CONFIGURATION_INTERVAL` | `30` | No | - | Poll interval in seconds for re-reading the logger configuration file. |
| `logger.configuration.path` | `LOGGER_CONFIGURATION_PATH` | `/app/log-config/logging.levels.json` | No | - | Absolute path to the logger configuration file. |

Example `logging.levels.json`:

```json
{
  "loggerLevels": {
    "com.epam.aidial.evaluation": {
      "defaultLevel": "DEBUG",
      "configuredLevel": "TRACE",
      "validTill": 1735689600000
    }
  }
}
```

`configuredLevel` is applied until `validTill` (epoch millis); after that the logger reverts to `defaultLevel`.

#### 2.4.3 Method Trace Interceptor

Opt-in entry/exit logging of every method on `@LogExecution`-annotated beans (troubleshooting only — arguments and return values are logged verbatim).

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `app.customizable-trace-interceptor.enabled` | `CUSTOMIZABLE_TRACE_INTERCEPTOR_ENABLED` | `false` | No | - | Registers the trace interceptor and its advisor. |
| `app.customizable-trace-interceptor.messages.ENTER` | - | `Enter: $[methodName]($[arguments])` | No | `app.customizable-trace-interceptor.enabled=true` | Method-entry message template (Spring `CustomizableTraceInterceptor` placeholders). Map entries are set in YAML only. |
| `app.customizable-trace-interceptor.messages.EXIT` | - | `Exit:  $[methodName]() in $[invocationTime]ms → $[returnValue]` | No | `app.customizable-trace-interceptor.enabled=true` | Method-exit message template. |
| `app.customizable-trace-interceptor.messages.EXCEPTION` | - | `Exception: $[methodName]() in $[invocationTime]ms` | No | `app.customizable-trace-interceptor.enabled=true` | Message template when a method throws. |
| `app.trace-log-advisor.expression` | `APP_TRACE_LOG_ADVISOR_EXPRESSION` | `@within(com.epam.aidial.evaluation.runner.config.logging.LogExecution)` | No | `app.customizable-trace-interceptor.enabled=true` | AspectJ pointcut selecting the methods the interceptor wraps. |

#### 2.4.4 Correlation ID

Every HTTP request is assigned a correlation ID that appears in access logs, application logs, and the response headers. If the inbound request carries a valid `X-Correlation-Id` header (16–32 alphanumeric characters) it is reused; otherwise a new ID is generated from the OpenTelemetry trace ID when present, or randomly when not.

### 2.5 Threading

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `spring.threads.virtual.enabled` | `VIRTUAL_THREADS_ENABLED` | `true` | No | - | JVM-wide thread mode for Spring Boot's own executors, the test-suite-run job executor, and every run's worker executor. Set `false` to run them on platform threads instead of virtual threads so a sampling profiler or thread dump can attribute CPU hotspots to real OS threads (virtual threads are invisible to samplers) — a troubleshooting opt-out, not a recommended production setting. Cancellation behaviour (interrupt-driven `shutdownNow()`) is identical in both modes. |

### 2.6 MCP Server (inbound)

Spring AI's MCP server, exposed under root `spring.ai.mcp.server.*`. This is the **inbound** MCP endpoint agents connect to in order to drive this application (tool groups such as `list_deployments`/`get_deployment`) — distinct from [5.4 DIAL MCP Client](#54-dial-mcp-client), which configures this application as an **outbound** MCP client calling toolset deployments through DIAL Core's MCP proxy. See [`docs/patterns/mcp-server.md`](patterns/mcp-server.md) for the architecture (caller identity, result/error encoding, session model).

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `spring.ai.mcp.server.enabled` | `SPRING_AI_MCP_SERVER_ENABLED` | `false` | No | - | Enables the inbound MCP server. When `false`, the MCP transport endpoint (`/mcp`) answers HTTP 404 and no tool is reachable; REST is unaffected. |
| `spring.ai.mcp.server.stdio` | `SPRING_AI_MCP_SERVER_STDIO` | `false` | No | `spring.ai.mcp.server.enabled=true` | Enables the stdio transport (for a locally-spawned MCP client). Left `false`; this application is reached over HTTP only. |
| `spring.ai.mcp.server.name` | `SPRING_AI_MCP_SERVER_NAME` | `ai-dial-admin-evaluation-framework-backend` | No | `spring.ai.mcp.server.enabled=true` | Server name reported in the MCP `initialize` response. |
| `spring.ai.mcp.server.version` | `SPRING_AI_MCP_SERVER_VERSION` | `@project.version@` (resolved at build time to the Gradle project version) | No | `spring.ai.mcp.server.enabled=true` | Server version reported in the MCP `initialize` response. |
| `spring.ai.mcp.server.type` | `SPRING_AI_MCP_SERVER_TYPE` | `SYNC` | No | `spring.ai.mcp.server.enabled=true` | `SYNC` or `ASYNC` server implementation. `SYNC` is required for the request-thread caller-identity model (see the pattern doc) — Spring AI's servlet sync-server customizer sets `immediateExecution(true)`, running tool bodies on the HTTP request thread. |
| `spring.ai.mcp.server.protocol` | `SPRING_AI_MCP_SERVER_PROTOCOL` | `STATELESS` | No | `spring.ai.mcp.server.enabled=true` | Supported: `STATELESS` (default; one `application/json` JSON-RPC response per POST, no sessions, replica-agnostic) and `STREAMABLE` (SSE responses, in-memory `Mcp-Session-Id` sessions per JVM — needs a single replica or sticky sessions). Both functionally tested. Both serve exactly the configured `mcp-endpoint` path, which the `SecurityConfiguration` authentication matcher authenticates. `SSE` is deprecated and unsupported by this application — the security matcher does not cover its endpoints (`/sse`, `/mcp/message`). |
| `spring.ai.mcp.server.capabilities.tool` | `SPRING_AI_MCP_SERVER_CAPABILITIES_TOOL` | `true` | No | `spring.ai.mcp.server.enabled=true` | Advertises the `tools` MCP capability. |
| `spring.ai.mcp.server.capabilities.resource` | `SPRING_AI_MCP_SERVER_CAPABILITIES_RESOURCE` | `false` | No | `spring.ai.mcp.server.enabled=true` | Advertises the `resources` MCP capability. Not used in this version — no resource is registered. |
| `spring.ai.mcp.server.capabilities.prompt` | `SPRING_AI_MCP_SERVER_CAPABILITIES_PROMPT` | `false` | No | `spring.ai.mcp.server.enabled=true` | Advertises the `prompts` MCP capability. Not used in this version — no prompt is registered. |
| `spring.ai.mcp.server.capabilities.completion` | `SPRING_AI_MCP_SERVER_CAPABILITIES_COMPLETION` | `false` | No | `spring.ai.mcp.server.enabled=true` | Advertises the `completions` MCP capability. Not used in this version. |
| `spring.ai.mcp.server.streamable-http.mcp-endpoint` | `SPRING_AI_MCP_SERVER_STREAMABLE_HTTP_MCP_ENDPOINT` | `/mcp` | No | `spring.ai.mcp.server.enabled=true` | HTTP path of the MCP endpoint, served by both the `STATELESS` and `STREAMABLE` transports. Read by `SecurityConfiguration` via `@Value` to build the authentication matcher, so overriding this path can never leave the endpoint unauthenticated. |
| `spring.ai.mcp.server.streamable-http.disallow-delete` | `SPRING_AI_MCP_SERVER_STREAMABLE_HTTP_DISALLOW_DELETE` | `false` | No | `spring.ai.mcp.server.enabled=true` | When `true`, disallows the `DELETE` method (session termination) on the endpoint. Only meaningful for `protocol=STREAMABLE`; `STATELESS` registers no `DELETE` route. |
| `spring.ai.mcp.server.annotation-scanner.enabled` | `SPRING_AI_MCP_SERVER_ANNOTATION_SCANNER_ENABLED` | `true` | No | `spring.ai.mcp.server.enabled=true` | Enables Spring AI's `@McpTool` annotation scanner, which discovers every `@McpTool`-annotated method on any Spring bean (including a `@TestConfiguration` bean, used by the test harness's probe tool). |
| `spring.ai.mcp.server.instructions` | `SPRING_AI_MCP_SERVER_INSTRUCTIONS` | multi-line workflow guidance (see `application.yml`) | No | `spring.ai.mcp.server.enabled=true` | Free-text guidance returned in the MCP `initialize` response, describing the intended agent workflow (discover deployments → create suite → try-out loop → schema/test cases → metrics → run → poll `get_run` → results/summary). Later tool groups are named by their planned tool names. |

---

## 3. Security

### 3.1 Mode

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `config.rest.security.mode` | `CONFIG_REST_SECURITY_MODE` | `oidc` | No | - | Security mode. `oidc` enforces JWT authentication; `none` disables authentication (local development and functional tests only). |
| `config.rest.security.disable-swagger-authorization` | `CONFIG_REST_SECURITY_DISABLE_SWAGGER_AUTHORIZATION` | `true` | No | - | When `true`, Swagger UI is reachable without a JWT even in `oidc` mode. |
| `config.rest.security.default.allowedRoles` | `CONFIG_REST_SECURITY_DEFAULT_ALLOWEDROLES` | `admin` | No | - | Default role(s) allowed to call secured endpoints when a provider does not supply its own `allowedRoles`. |

### 3.2 Identity Providers

Identity providers are configured under `providers.<id>.*` as a map keyed by provider id. Each entry defines how one OIDC issuer's JWTs are validated.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `providers.<id>.issuer` | `PROVIDERS_<ID>_ISSUER` | - | Yes | `config.rest.security.mode=oidc` | Expected `iss` claim value. Tenant id or full issuer URL. |
| `providers.<id>.jwkSetUri` | `PROVIDERS_<ID>_JWKSETURI` | - | Yes | `config.rest.security.mode=oidc` | JWKS endpoint used to verify token signatures. |
| `providers.<id>.audiences` | `PROVIDERS_<ID>_AUDIENCES` | - | Yes | `config.rest.security.mode=oidc` | Accepted `aud` claim values. |
| `providers.<id>.roleClaims` | `PROVIDERS_<ID>_ROLECLAIMS` | - | No | `config.rest.security.mode=oidc` | JWT claim names to look up role values in (union of all configured paths, not "first non-empty wins"). Also consulted, when this bean is present, for DIAL API-Key introspection's JWT-rooted role resolution — see `config.rest.security.api-key.user-claims-role-claim` below. |
| `providers.<id>.principalClaim` | `PROVIDERS_<ID>_PRINCIPALCLAIM` | - | Yes | `config.rest.security.mode=oidc` | JWT claim used for the authenticated principal name. |
| `providers.<id>.aliases` | `PROVIDERS_<ID>_ALIASES` | - | No | `config.rest.security.mode=oidc` | Alternate `iss` values also accepted for this provider (e.g. Azure tenant aliases). |
| `providers.<id>.allowedRoles` | `PROVIDERS_<ID>_ALLOWEDROLES` | - | No | `config.rest.security.mode=oidc` | Provider-scoped override of `config.rest.security.default.allowedRoles`. |

Example provider entry:

```yaml
providers:
  azure:
    issuer: <tenant-id>                       # or full issuer URL
    jwkSetUri: https://login.microsoftonline.com/<tenant-id>/discovery/v2.0/keys
    audiences:
      - <client-id>
    roleClaims:
      - roles
    principalClaim: sub
    aliases:
      - login.microsoftonline.com
      - sts.windows.net
    allowedRoles:
      - admin
```

### 3.3 JWT Claim Resolution

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `security.jwt.user-claim` | `SECURITY_JWT_USER_CLAIM` | `sub` | No | `config.rest.security.mode=oidc` | JWT claim used by `AuthorResolver` to populate `createdBy`/`updatedBy` on domain entities. Falls back to `"anonymous"` when `config.rest.security.mode=none`. |
| `security.jwt.resolve-user-name` | `SECURITY_JWT_RESOLVE_USER_NAME` | `false` | No | `config.rest.security.mode=oidc` | When `true`, `AuthorResolver` calls DIAL Core `GET /v1/user/info` with the caller's bearer token and stores `userDisplayName` in `createdBy` instead of the raw claim value. Falls back to the claim value when `userDisplayName` is missing/blank or Core responds with an error. The stored value is a snapshot taken at creation time. |

### 3.4 DIAL API-Key Authentication

An alternative to OIDC/JWT bearer tokens: a caller may authenticate with an `Api-Key` header instead, validated by delegating to DIAL Core's `GET /v1/user/info`. Only active when `config.rest.security.mode=oidc`.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `config.rest.security.api-key.enabled` | `API_KEY_ENABLED` | `false` | No | `config.rest.security.mode=oidc` | Enables DIAL API-Key authentication via the `Api-Key` request header. |
| `config.rest.security.api-key.core-url` | `API_KEY_CORE_URL` | - | Conditional | `config.rest.security.api-key.enabled=true` | Base URL of the DIAL Core instance used to introspect API keys via `GET /v1/user/info`. Startup fails when blank and API-key auth is enabled. |
| `config.rest.security.api-key.cache-ttl-seconds` | `API_KEY_CACHE_TTL_SECONDS` | `60` | No | `config.rest.security.api-key.enabled=true` | Time-to-live, in seconds, for cached successful introspection results. |
| `config.rest.security.api-key.cache-max-size` | `API_KEY_CACHE_MAX_SIZE` | `10000` | No | `config.rest.security.api-key.enabled=true` | Maximum number of cached introspection results. |
| `config.rest.security.api-key.request-timeout-ms` | `API_KEY_REQUEST_TIMEOUT_MS` | `3000` | No | `config.rest.security.api-key.enabled=true` | Connect/read timeout, in milliseconds, for the introspection call to DIAL Core. |
| `config.rest.security.api-key.key-roles-mapping` | `API_KEY_KEY_ROLES_MAPPING` | - | Conditional | `config.rest.security.api-key.enabled=true` | JSON object mapping DIAL Core project-key role names to lists of this service's authority strings. At least one of `key-roles-mapping` / `jwt-roles-mapping` must be non-empty, otherwise startup fails. |
| `config.rest.security.api-key.jwt-roles-mapping` | `API_KEY_JWT_ROLES_MAPPING` | - | Conditional | `config.rest.security.api-key.enabled=true` | JSON object mapping DIAL Core roles from the JWT-rooted per-request-key response shape (`userClaims`) to lists of this service's authority strings. At least one of `key-roles-mapping` / `jwt-roles-mapping` must be non-empty, otherwise startup fails. |
| `config.rest.security.api-key.user-claims-role-claim` | `API_KEY_USER_CLAIMS_ROLE_CLAIM` | `roles` | No | `config.rest.security.api-key.enabled=true` | Fallback claim name read out of the introspection response's `userClaims` object to obtain the caller's raw roles. When `config.rest.security.mode=oidc` (so `providers.<id>.*` is configured) and the `userClaims.iss` value matches a configured provider's accepted issuers, that provider's `roleClaims` is used instead (same resolution as bearer-JWT authorities); this property is only the fallback used when no `providers` bean exists (`mode=none`), `iss` is absent from `userClaims`, or no provider matches the issuer. |
| `config.rest.security.api-key.startup-probe` | `API_KEY_STARTUP_PROBE` | `true` | No | `config.rest.security.api-key.enabled=true` | When `true`, the service calls DIAL Core's `/v1/user/info` at startup to verify connectivity and fails to start if Core is unreachable or misconfigured. |

### 3.5 DIAL Application Mode

When enabled, evaluation runs are triggered via a DIAL Core Application Route using the user's JWT, and DIAL Core's per-request key (PRK) is used for deployment invocations instead of the JWT. **Requires `config.rest.security.api-key.enabled=true`** as a hard prerequisite, since the internal eval endpoint (`POST /api/internal/runs/{runId}/execute`) is authenticated by the DIAL API-Key auth chain.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial-app-proxy.enabled` | `DIAL_APP_PROXY_ENABLED` | `false` | No | - | Enables DIAL Application Routes mode. When `false`, eval runs are dispatched in-process with the user's JWT (existing behavior). When `true`, runs are triggered via DIAL Core's Application Route, which generates a per-request key (PRK) for deployment invocations. **Requires `config.rest.security.api-key.enabled=true`.** |
| `dial-app-proxy.deployment-name` | `DIAL_APP_PROXY_DEPLOYMENT_NAME` | `EF` | No | `dial-app-proxy.enabled=true` | Name of the DIAL Core deployment under which EF is registered as an application. This name appears in the route URL: `POST /v1/deployments/{deploymentName}/route/api/internal/runs/{runId}/execute`. |
| `dial-app-proxy.heartbeat-interval-ms` | `DIAL_APP_PROXY_HEARTBEAT_INTERVAL_MS` | `30000` | No | `dial-app-proxy.enabled=true` | Interval, in milliseconds, at which the internal eval endpoint emits a heartbeat SSE event to keep the DIAL Core connection alive. DIAL Core's idle timeout is 300s; a 30s heartbeat provides a 10x safety margin. |
| `dial-app-proxy.trigger-read-timeout-ms` | `DIAL_APP_PROXY_TRIGGER_READ_TIMEOUT_MS` | `43200000` | No | `dial-app-proxy.enabled=true` | Read timeout, in milliseconds, for the `DialRouteTriggerClient` HTTP call to DIAL Core's Application Route. Set to a high value (default 12 hours) to allow long-running eval connections to remain open without timing out. |

---

## 4. Data Layer

The application uses a **dual datasource architecture**: a **meta** database for domain entities (test suites, test cases, runs) and an **analytics** database for test case execution results and metric summaries.

### 4.1 Meta Datasource

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `datasource.meta.vendor` | `DATASOURCE_META_VENDOR` | `POSTGRES` | No | - | Meta database vendor. Only `POSTGRES` is currently supported. |
| `datasource.meta.auth.type` | `DATASOURCE_META_AUTH_TYPE` | `basic` | No | - | Meta authentication strategy. `basic` uses the username/password pair; `azure` obtains short-lived Azure AD tokens. |
| `postgres.meta.datasource.url` | `POSTGRES_META_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/evaluation_db` | Recommended | - | Meta JDBC base URL without query parameters. Override in every non-local environment. |
| `postgres.meta.datasource.connection-params` | `POSTGRES_META_DATASOURCE_CONNECTION_PARAMS` | - | No | - | JDBC query parameters appended to the URL (e.g. `reWriteBatchedInserts=true`). Empty by default. |
| `postgres.meta.datasource.driver-class-name` | `POSTGRES_META_DATASOURCE_DRIVER_CLASS_NAME` | `org.postgresql.Driver` | No | - | JDBC driver class. |
| `postgres.meta.datasource.username` | `POSTGRES_META_DATASOURCE_USERNAME` | `postgres` | Conditional | `datasource.meta.auth.type=azure` | Database username. For `basic` auth the default is safe for local development; for `azure` auth this MUST be the Azure AD identity username. |
| `postgres.meta.datasource.password` | `POSTGRES_META_DATASOURCE_PASSWORD` | `postgres` | Recommended | `datasource.meta.auth.type=basic` | Database password. The default is intended for local development only. Override via environment variable in every non-local environment. Unused when `datasource.meta.auth.type=azure`. |
| `postgres.meta.datasource.schema` | `POSTGRES_META_DATASOURCE_SCHEMA` | `public` | No | - | Database schema for meta entities and Flyway migrations. |

### 4.2 Analytics Datasource

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `datasource.analytics.vendor` | `DATASOURCE_ANALYTICS_VENDOR` | `POSTGRES` | No | - | Analytics database vendor. Only `POSTGRES` is currently supported. |
| `datasource.analytics.auth.type` | `DATASOURCE_ANALYTICS_AUTH_TYPE` | `basic` | No | - | Analytics authentication strategy. Same semantics as `datasource.meta.auth.type`. |
| `postgres.analytics.datasource.url` | `POSTGRES_ANALYTICS_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/evaluation_analytics_db` | Recommended | - | Analytics JDBC base URL without query parameters. Override in every non-local environment. |
| `postgres.analytics.datasource.connection-params` | `POSTGRES_ANALYTICS_DATASOURCE_CONNECTION_PARAMS` | `reWriteBatchedInserts=true` | No | - | JDBC query parameters appended to the URL. The default enables batched-insert rewriting for the analytics write path. |
| `postgres.analytics.datasource.driver-class-name` | `POSTGRES_ANALYTICS_DATASOURCE_DRIVER_CLASS_NAME` | `org.postgresql.Driver` | No | - | JDBC driver class. |
| `postgres.analytics.datasource.username` | `POSTGRES_ANALYTICS_DATASOURCE_USERNAME` | `postgres` | Conditional | `datasource.analytics.auth.type=azure` | Database username. For `azure` auth this MUST be the Azure AD identity username. |
| `postgres.analytics.datasource.password` | `POSTGRES_ANALYTICS_DATASOURCE_PASSWORD` | `postgres` | Recommended | `datasource.analytics.auth.type=basic` | Database password. The default is intended for local development only. Unused when `datasource.analytics.auth.type=azure`. |
| `postgres.analytics.datasource.schema` | `POSTGRES_ANALYTICS_DATASOURCE_SCHEMA` | `public` | No | - | Database schema for analytics entities and Flyway migrations. |

### 4.3 Azure AD Authentication

For Azure-managed PostgreSQL, set `datasource.meta.auth.type=azure` and/or `datasource.analytics.auth.type=azure` and configure Azure credential resolution.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `auth.azure.type` | `AUTH_AZURE_TYPE` | `none` | Conditional | `datasource.meta.auth.type=azure OR datasource.analytics.auth.type=azure` | Azure credential type. `managed` creates an Azure `TokenCredential` bean automatically. Leave at `none` only when you supply your own `TokenCredential` bean via custom configuration. |

Minimal example:

```yaml
datasource:
  meta:
    auth:
      type: azure
  analytics:
    auth:
      type: azure
auth:
  azure:
    type: managed
postgres:
  meta:
    datasource:
      username: <azure-ad-identity-username>
  analytics:
    datasource:
      username: <azure-ad-identity-username>
```

The application automatically obtains and refreshes Azure AD tokens for database authentication; operators do not manage token lifetimes.

### 4.4 Flyway

Spring Boot's Flyway auto-config is disabled (`spring.flyway.enabled=false`); Flyway is configured manually against both datasources. Migration files are loaded from `classpath:db/migration/meta/${datasource.meta.vendor}/` (meta) and `classpath:db/migration/analytics/${datasource.analytics.vendor}/` (analytics). Both Flyway runners use `baselineOnMigrate=true` and `validateMigrationNaming=true`, and both wait on datasource validation before applying migrations.

Flyway itself has no operator-facing tunables in this service beyond the datasource connection settings above and the `datasource.*.vendor` selector that determines the migration path.

### 4.5 Datasource Validation

At startup the application validates that the meta and analytics datasources do not point to the same `(database, schema)` pair. Sharing a database with different schemas is allowed. The application also verifies that the configured `datasource.analytics.vendor` has an available repository implementation. Validation failures abort startup.

---

## 5. DIAL Integration

### 5.1 DIAL Core Client

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial.components.core.base-url` | `DIAL_CORE_URL` | `http://localhost:8085` | No | - | Base URL for DIAL Core API. |
| `dial.components.core.connect-timeout-ms` | `DIAL_CORE_CONNECT_TIMEOUT_MS` | `5000` | No | - | Connection timeout in milliseconds. |
| `dial.components.core.read-timeout-ms` | `DIAL_CORE_READ_TIMEOUT_MS` | `30000` | No | - | Read timeout in milliseconds for metadata calls. |
| `dial.components.core.retry.max-attempts` | `DIAL_CORE_RETRY_MAX_ATTEMPTS` | `3` | No | - | Maximum retry attempts for transient failures. |
| `dial.components.core.retry.delay-ms` | `DIAL_CORE_RETRY_DELAY_MS` | `1000` | No | - | Initial retry delay in milliseconds. |
| `dial.components.core.retry.multiplier` | `DIAL_CORE_RETRY_MULTIPLIER` | `2.0` | No | - | Exponential backoff multiplier. |
| `dial.components.core.try-out.read-timeout-ms` | `DIAL_CORE_TRY_OUT_READ_TIMEOUT_MS` | `3600000` | No | - | Read (idle) timeout for try-it-out deployment invocations (1 hour default). Set far above the metadata read timeout so long-running deployments — slow LLM inference, agents, streaming responses — are not cut off mid-response. |

### 5.2 DIAL API Key

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial.api-key` | `DIAL_EF_API_KEY` | - | Yes | - | DIAL Core API key for the Evaluation Framework service account. Validated via `@NotBlank`; the application fails fast at startup when unset. Used for deployment metadata calls, try-it-out invocations, MCP proxy calls, and file storage operations. |

### 5.3 DIAL File Storage

Files referenced by test cases with `FILE`-typed schema fields are stored in DIAL Core's file storage API, accessed via the shared `dial.api-key`.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial.file-storage.bucket-alias` | `DIAL_FILE_STORAGE_BUCKET_ALIAS` | `@ef` | No | - | Client-facing bucket alias used in file references (e.g. `@ef/suites/{suiteId}/{filename}`). The real DIAL bucket is discovered at runtime on the first file operation. |
| `dial.file-storage.max-file-size-bytes` | `DIAL_FILE_STORAGE_MAX_FILE_SIZE_BYTES` | `52428800` | No | - | Maximum size per uploaded file in bytes (50 MB default). |
| `dial.file-storage.max-files-per-suite` | `DIAL_FILE_STORAGE_MAX_FILES_PER_SUITE` | `100` | No | - | Maximum number of files stored per test suite. |
| `dial.file-storage.max-files-per-dataset` | `DIAL_FILE_STORAGE_MAX_FILES_PER_DATASET` | `100` | No | - | Maximum number of files stored per dataset (counts uploads under `@ef/datasets/{datasetId}/`). |
| `dial.file-storage.connect-timeout-ms` | `DIAL_FILE_STORAGE_CONNECT_TIMEOUT_MS` | `5000` | No | - | HTTP connection timeout for DIAL file operations. |
| `dial.file-storage.read-timeout-ms` | `DIAL_FILE_STORAGE_READ_TIMEOUT_MS` | `30000` | No | - | HTTP read timeout for DIAL file operations. |

Spring multipart upload limits must be sized to accept the configured per-file cap plus multipart envelope overhead:

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `spring.servlet.multipart.max-file-size` | `SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE` | `50MB` | No | - | Spring-level maximum size of a single multipart part. Must be greater than or equal to `dial.file-storage.max-file-size-bytes`. |
| `spring.servlet.multipart.max-request-size` | `SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE` | `55MB` | No | - | Spring-level maximum total multipart request size. |

When `dial.file-storage.*` is configured and the bucket is successfully discovered, the `dialFileStorage` indicator of the actuator `readiness` health group is `UP`; otherwise it is `DOWN`. The actuator `health` endpoint is not exposed by default (see [Actuator](#22-actuator)).

### 5.4 DIAL MCP Client

Configuration for MCP (Model Context Protocol) tool invocations routed through DIAL Core's MCP proxy.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial.mcp.connect-timeout-ms` | `DIAL_MCP_CONNECT_TIMEOUT_MS` | `5000` | No | - | Connection timeout in milliseconds. |
| `dial.mcp.read-timeout-ms` | `DIAL_MCP_READ_TIMEOUT_MS` | `120000` | No | - | Read timeout in milliseconds. Higher than the DIAL Core metadata client because MCP tool execution latency can be significant. |

### 5.5 DIAL ADAS Client

Configuration for dial-adas, an external analytics service queried for `GET /api/v1/test-suite-runs/{id}/costs` (average test-case execution cost and average metric-evaluation cost, computed from `dial_usage_log` aggregate queries correlated by the run's OTel baggage).

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial.adas.base-url` | `DIAL_ADAS_URL` | `http://localhost:8087` | No | - | Base URL for the dial-adas query-execute API. |
| `dial.adas.connect-timeout-ms` | `DIAL_ADAS_CONNECT_TIMEOUT_MS` | `5000` | No | - | Connection timeout in milliseconds. |
| `dial.adas.read-timeout-ms` | `DIAL_ADAS_READ_TIMEOUT_MS` | `30000` | No | - | Read timeout in milliseconds. |

### 5.6 DIAL ADAS Client — Query Result Extension

Opt-in extension that attaches a derived `total_cost` key to each row of a `row`-mode `test_suite_runs` structured-query result page (see [test-suite-runs-query-entity pattern](patterns/test-suite-runs-query-entity.md)). Disabled by default. When enabled, a dedicated dial-adas client/`RestClient` pair and a dedicated executor are registered alongside — and never shared with — the normal client documented in [5.5 DIAL ADAS Client](#55-dial-adas-client).

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `query-dsl.extension.test-suite-run.cost.enabled` | `QUERY_DSL_EXTENSION_TEST_SUITE_RUN_COST_ENABLED` | `false` | No | - | Enables the `total_cost` result-page extension for row-mode `test_suite_runs` structured queries. When `false` (default), no dial-adas lookup is performed for the query and no `total_cost` key is added to any row. |
| `query-dsl.extension.test-suite-run.cost.timeout-sec` | `QUERY_DSL_EXTENSION_TEST_SUITE_RUN_COST_TIMEOUT_SEC` | `2` | Conditional | `query-dsl.extension.test-suite-run.cost.enabled=true` | Authoritative end-to-end deadline, in seconds, for the request thread's wait on the per-page cost lookup; also sets both the connect and read timeout of the dedicated extension dial-adas client as a best-effort cleanup backstop, never a second deadline. Minimum `1`. |

### 5.7 DIAL Scheduler (scheduled suite runs)

Scheduled test suite runs are delegated to the DIAL Core scheduler application. EF stores no schedules locally; it creates and manages them in the scheduler using the caller's credential. When a schedule fires, the scheduler calls `POST {eval-base-url}/api/v1/test-suites/{suiteId}/runs` with the credential it holds for `service-id`.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `dial.scheduler.app-id` | `SCHEDULER_APP_ID` | `public/dial_scheduler__1.0.0` | No | - | DIAL application id of the scheduler. Used in `{DIAL_URL}/v1/deployments/applications/{app-id}/route/v1/schedules/`. The `/` in the id is kept as a path separator. |
| `dial.scheduler.eval-base-url` | `SCHEDULER_EVAL_BASE_URL` | - | Conditional | schedule create/edit | Base URL, reachable from the scheduler, of this backend (for example `http://dial-admin-evaluation-backend.dial-admin.svc.cluster.local:80`). The scheduler calls `{base}/api/v1/test-suites/{suiteId}/runs`. Creating or editing a schedule is rejected with HTTP 400 while it is blank. |
| `dial.scheduler.service-id` | `SCHEDULER_SERVICE_ID` | `dial-native` | No | - | Scheduler `service_id` that selects the credential the scheduler uses when calling EF. |
| `dial.scheduler.timeout-seconds` | `SCHEDULER_TIMEOUT_SECONDS` | `120` | No | - | Timeout, in seconds, the scheduler applies to each run-trigger call. Minimum `1`. |
| `dial.scheduler.fire-detail-timeout-ms` | `SCHEDULER_FIRE_DETAIL_TIMEOUT_MS` | `10000` | No | schedule run-history listing | Overall deadline, in milliseconds, for resolving the EF run links of one page of fire history. Detail calls unfinished by then are cancelled and those fires are returned without a run link (retried on the next request). Minimum `1`. |

### 5.8 DIAL Application Route Registration

When `dial-app-proxy.enabled=true`, EF must be registered as a DIAL Application via a DIAL Application Route so that DIAL Core can trigger eval runs and issue per-request keys (PRKs). The following DIAL Core deployment/application configuration is required (exact format depends on your DIAL Core version; this is a reference):

```json
{
  "applications": {
    "EF": {
      "displayName": "Evaluation Framework",
      "routes": {
        "run_execute": {
          "paths": ["/api/internal/runs/[^/]+/execute$"],
          "methods": ["POST"],
          "rewritePath": true,
          "upstreams": [{"endpoint": "http://ef-backend:8080"}],
          "attachmentPaths": {
            "requestBody": []
          }
        }
      }
    }
  }
}
```

**Route Details:**
- **Public URL:** `POST /v1/deployments/EF/route/api/internal/runs/{runId}/execute`
- **EF receives at:** `POST http://ef-backend:8080/api/internal/runs/{runId}/execute`
- **DIAL Core injects:** `Api-Key: <per-request-key>` header, `X-DIAL-APPLICATION-ID: EF` header (inferred from the route context)
- **Deployment name:** must match `dial-app-proxy.deployment-name` configuration (default `EF`)

**Bucket access:** EF's DIAL Core deployment registration must grant bucket access to EF's file bucket (configured as `dial.file-storage.bucket-alias`, default `@ef`) so that DIAL Core's auto-sharing mechanism can propagate file access from EF to evaluated deployments when file references are included in test case requests. Consult your DIAL Core documentation on deploying and registering applications with bucket access.

**Network isolation (recommended):** Withholding `/api/internal/**` from public ingress is a recommended (but not strictly required) defense-in-depth measure. Authentication is enforced by the DIAL API-Key auth chain regardless; this is an additional security layer.

---

## 6. Evaluation Engine

### 6.1 Test Suite Run — SSE

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-suite-run.sse.timeout-minutes` | `TEST_SUITE_RUN_SSE_TIMEOUT_MINUTES` | `30` | No | - | SSE client connection timeout in minutes. |
| `test-suite-run.sse.cleanup-interval-ms` | `TEST_SUITE_RUN_SSE_CLEANUP_INTERVAL_MS` | `300000` | No | - | Default heartbeat interval for SSE emitters that were not created with a custom interval (e.g. the internal DIAL App endpoint's 30s), in milliseconds. A stale emitter is pruned once a heartbeat send fails. |

### 6.2 Test Suite Run — Execution Settings

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-suite-run.execution.default-concurrency-level` | `TEST_SUITE_RUN_EXECUTION_DEFAULT_CONCURRENCY_LEVEL` | `1` | No | - | Default number of parallel test case executions per run. |
| `test-suite-run.execution.max-concurrency-level` | `TEST_SUITE_RUN_EXECUTION_MAX_CONCURRENCY_LEVEL` | `5` | No | - | Upper bound on concurrency per run (runs requesting a higher `execution.concurrencyLevel` are rejected with HTTP 400). Exposed to clients via `GET /api/v1/test-suite-runs/config`. |
| `test-suite-run.execution.default-request-timeout-ms` | `TEST_SUITE_RUN_EXEC_DEFAULT_TIMEOUT` | `600000` | No | - | Default per-request timeout in milliseconds. |
| `test-suite-run.execution.max-request-timeout-ms` | `TEST_SUITE_RUN_EXEC_MAX_TIMEOUT` | `1200000` | No | - | Upper bound on per-request timeout. |
| `test-suite-run.execution.default-rate-limit-rps` | `TEST_SUITE_RUN_EXECUTION_DEFAULT_RATE_LIMIT_RPS` | - | No | - | Default run-wide pacing of test-case-run submissions (runs per second) when a run request has no `executionSettings`. Unset (default) or non-positive means no rate limit. Not set in `application.yml`. |
| `test-suite-run.execution.result-batch-size` | `TEST_SUITE_RUN_EXECUTION_RESULT_BATCH_SIZE` | `100` | No | - | Number of results buffered before flushing to the analytics database. |
| `test-suite-run.execution.max-response-size-bytes` | `TEST_SUITE_RUN_EXEC_MAX_RESP_BODY_BYTES` | `52428800` | No | - | Maximum captured response body size in bytes before truncation (50 MB default). |
| `test-suite-run.execution.header-blacklist` | `TEST_SUITE_RUN_EXECUTION_HEADER_BLACKLIST` | `[Authorization, Host, Content-Length, Transfer-Encoding, Connection, traceparent, tracestate]` | No | - | HTTP headers silently stripped from evaluation requests before they are forwarded. |

### 6.3 Test Suite Run — Retry Settings

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-suite-run.retry.default-max-retries` | `TEST_SUITE_RUN_RETRY_DEFAULT_MAX_RETRIES` | `0` | No | - | Default maximum retry count per call. `0` disables retries. |
| `test-suite-run.retry.max-max-retries` | `TEST_SUITE_RUN_RETRY_MAX_MAX_RETRIES` | `10` | No | - | Upper bound on per-call retry count. |
| `test-suite-run.retry.default-retry-delay-ms` | `TEST_SUITE_RUN_RETRY_DEFAULT_RETRY_DELAY_MS` | `1000` | No | - | Default base delay between retries in milliseconds. |
| `test-suite-run.retry.max-retry-delay-ms` | `TEST_SUITE_RUN_RETRY_MAX_RETRY_DELAY_MS` | `60000` | No | - | Upper bound on retry delay in milliseconds. |
| `test-suite-run.retry.default-retry-backoff-multiplier` | `TEST_SUITE_RUN_RETRY_DEFAULT_RETRY_BACKOFF_MULTIPLIER` | `2.0` | No | - | Default exponential backoff multiplier. |
| `test-suite-run.retry.max-retry-backoff-multiplier` | `TEST_SUITE_RUN_RETRY_MAX_RETRY_BACKOFF_MULTIPLIER` | `10.0` | No | - | Upper bound on backoff multiplier. |

### 6.4 Test Suite Run — Run Config

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-suite-run.run-config.max-number-of-runs` | `TEST_SUITE_RUN_RUN_CONFIG_MAX_NUMBER_OF_RUNS` | `64` | No | - | Maximum value accepted for the `numberOfRuns` field of a test suite run request. |

### 6.5 Test Suite Run — Concurrency Limits

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-suite-run.limits.max-concurrent-runs-global` | `TEST_SUITE_RUN_LIMITS_MAX_CONCURRENT_RUNS_GLOBAL` | `20` | No | - | Maximum test suite runs that may execute concurrently across all suites. |
| `test-suite-run.limits.max-concurrent-runs-per-suite` | `TEST_SUITE_RUN_LIMITS_MAX_CONCURRENT_RUNS_PER_SUITE` | `5` | No | - | Maximum concurrent runs for a single test suite. |

### 6.6 Test Suite Run — Run Inputs

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-suite-run.run-inputs.retention-days` | `TEST_SUITE_RUN_RUN_INPUTS_RETENTION_DAYS` | `1` | No | - | Number of days to retain `test_case_run_inputs` rows after the parent run reaches a terminal state (COMPLETED or FAILED). Rows older than this threshold are deleted by the daily retention cleanup job. |

### 6.7 Analytics Results Batch Write

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `analytics.results.batch.max-items` | `ANALYTICS_RESULTS_BATCH_MAX_ITEMS` | `10000` | No | - | Maximum number of result items per batch write request. |
| `analytics.results.batch.max-request-size-bytes` | `ANALYTICS_RESULTS_BATCH_MAX_REQUEST_SIZE_BYTES` | `10485760` | No | - | Maximum request body size in bytes for a batch write (10 MB). Also enforced by `server.tomcat.max-http-post-size`. |
| `analytics.results.csv-import.max-file-size` | `ANALYTICS_RESULTS_CSV_IMPORT_MAX_FILE_SIZE` | `10MB` | No | - | Maximum CSV file size for the eval-results import endpoint (`POST /api/v1/test-suites/{id}/runs/import`). Requests exceeding this limit are rejected with HTTP 400 before parsing begins. |

### 6.8 Analytics Eval Summaries Batch Write

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `analytics.eval-summaries.batch.max-items` | `ANALYTICS_EVAL_SUMMARIES_BATCH_MAX_ITEMS` | `10000` | No | - | Maximum number of items per eval summary batch write request. |
| `analytics.eval-summaries.batch.max-request-size-bytes` | `ANALYTICS_EVAL_SUMMARIES_BATCH_MAX_REQUEST_SIZE_BYTES` | `10485760` | No | - | Maximum request body size in bytes for a batch write (10 MB). Also enforced by `server.tomcat.max-http-post-size`. |

### 6.9 Metric Providers

Metric declarations can be synced from one or more external metric provider services (each exposing `GET /metrics`). Providers are configured as a map keyed by provider id.

#### Sync schedule

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `metric-providers.sync.enabled` | `METRIC_PROVIDERS_SYNC_ENABLED` | `false` | Recommended | - | Enables the scheduled metric sync job. Default `false` is intended for local development only; operators SHOULD set this to `true` in any environment that needs to pick up metric declarations from a metric provider service. |
| `metric-providers.sync.cron` | `METRIC_PROVIDERS_SYNC_CRON` | `-` | No | `metric-providers.sync.enabled=true` | Cron expression for recurring sync (e.g. `0 */5 * * * *` for every five minutes). `-` disables recurring sync; the job still runs once at startup when `enabled=true`. |

#### Provider map

Each entry under `metric-providers.providers.<id>` defines one provider. The map key is the provider id (recorded as `provider_id` on synced metric declarations). The default configuration ships with two entries: `dial` (enabled by default) and `extra` (disabled by default, a ready-to-use slot for a second provider service).

Each entry carries its own `enabled` flag. Disabling an entry excludes it from the **sync job** only — metric declarations already synced from that provider stay in the catalog and are still evaluated via the provider's `/evaluate` endpoint during test suite runs. To stop all sync, use `metric-providers.sync.enabled=false`.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `metric-providers.providers.<id>.enabled` | `METRIC_PROVIDERS_<ID>_ENABLED` (stock ids) | - | Yes | - | Whether the sync job processes this provider entry. `@NotNull` — every entry present in configuration MUST define it (there is no Java-side default). Stock defaults: `dial` = `true`, `extra` = `false`. `false` skips the entry during sync but leaves its already-synced declarations usable for metric evaluation. |
| `metric-providers.providers.<id>.base-url` | `METRIC_PROVIDERS_<ID>_BASE_URL` (stock ids) | - | Yes | - | Base URL of the provider (e.g. `http://metric-service:8080`). `GET /metrics` and `/evaluate` are called against this. Validated via `@NotBlank` for every provider entry present (enabled or not, sync on or off); startup fails when blank. The default configuration for id `dial` resolves from `METRIC_PROVIDERS_DIAL_BASE_URL` with yaml fallback `http://localhost:8086`. |
| `metric-providers.providers.<id>.connect-timeout-ms` | `METRIC_PROVIDERS_<ID>_CONNECT_TIMEOUT_MS` (stock ids) | `5000` | No | - | HTTP connection timeout in milliseconds. Optional; an entry without it uses `metric-providers.defaults.connect-timeout-ms`. `5000` is the value shipped in `application.yml` for the stock `dial` and `extra` entries. |
| `metric-providers.providers.<id>.read-timeout-ms` | `METRIC_PROVIDERS_<ID>_READ_TIMEOUT_MS` (stock ids) | `150000` | No | - | HTTP read timeout in milliseconds. Optional; an entry without it uses `metric-providers.defaults.read-timeout-ms`. `150000` is the value shipped in `application.yml` for the stock `dial` and `extra` entries. |
| `metric-providers.providers` | - | `{dial: {...}, extra: {...}}` | No | - | Top-level provider map. An empty map disables sync for all providers. See the rows above for the fields each entry accepts. |
| `metric-providers.defaults.connect-timeout-ms` | `METRIC_PROVIDERS_DEFAULTS_CONNECT_TIMEOUT_MS` | `5000` | Yes | - | Connection timeout in milliseconds for every provider entry that does not set its own. `@NotNull`; startup fails when missing. |
| `metric-providers.defaults.read-timeout-ms` | `METRIC_PROVIDERS_DEFAULTS_READ_TIMEOUT_MS` | `30000` | Yes | - | Read timeout in milliseconds for every provider entry that does not set its own. `@NotNull`; startup fails when missing. |

Example:

```yaml
metric-providers:
  defaults:
    connect-timeout-ms: 5000
    read-timeout-ms: 30000
  providers:
    my-metrics:
      enabled: true
      base-url: http://metric-provider:8080
      read-timeout-ms: 150000   # overrides defaults; connect timeout falls back to 5000
    legacy-metrics:
      enabled: false          # kept in config, skipped by the sync job
      base-url: http://legacy-metric-provider:8080
  sync:
    enabled: true
    cron: "0 */5 * * * *"
```

#### Per-provider environment variable override

The stock `dial` and `extra` entries read their fields from explicit `${...}` placeholders in `application.yml`, so the following env vars work without editing YAML:

| Environment variable | Overrides | Notes |
|---|---|---|
| `METRIC_PROVIDERS_DIAL_ENABLED` | `metric-providers.providers.dial.enabled` | Default `true`. Set `false` to keep the entry configured but skip it during sync. |
| `METRIC_PROVIDERS_DIAL_BASE_URL` | `metric-providers.providers.dial.base-url` | Required in yaml as `@NotBlank`. |
| `METRIC_PROVIDERS_DIAL_CONNECT_TIMEOUT_MS` | `metric-providers.providers.dial.connect-timeout-ms` | Default `5000`. |
| `METRIC_PROVIDERS_DIAL_READ_TIMEOUT_MS` | `metric-providers.providers.dial.read-timeout-ms` | Default `150000`. |
| `METRIC_PROVIDERS_EXTRA_ENABLED` | `metric-providers.providers.extra.enabled` | Default `false`. Set `true` to activate the stock second provider slot. |
| `METRIC_PROVIDERS_EXTRA_BASE_URL` | `metric-providers.providers.extra.base-url` | Yaml fallback `http://localhost:8087`. Override before enabling the entry. |
| `METRIC_PROVIDERS_EXTRA_CONNECT_TIMEOUT_MS` | `metric-providers.providers.extra.connect-timeout-ms` | Default `5000`. |
| `METRIC_PROVIDERS_EXTRA_READ_TIMEOUT_MS` | `metric-providers.providers.extra.read-timeout-ms` | Default `150000`. |

To register a third or further provider without touching YAML, use Spring Boot's relaxed-binding form for map entries: the property path upper-cased, `.` replaced by `_` and `-` removed — e.g. `METRICPROVIDERS_PROVIDERS_CUSTOM_ENABLED`, `METRICPROVIDERS_PROVIDERS_CUSTOM_BASEURL` and optionally `METRICPROVIDERS_PROVIDERS_CUSTOM_READTIMEOUTMS` for a provider keyed `custom`. The `METRIC_PROVIDERS_<ID>_*` names above do **not** work for new ids (they only exist as placeholders for the stock entries). `enabled` and `base-url` are required; omitted timeouts fall back to `metric-providers.defaults`.

### 6.10 Metric Evaluation

Configuration for the in-process metric evaluation phase of test suite runs. After deployment evaluation completes, the system calls each configured metric provider's `/evaluate` endpoint.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `metric-evaluation.default-concurrency-per-provider` | `METRIC_EVALUATION_DEFAULT_CONCURRENCY_PER_PROVIDER` | `5` | No | - | Maximum concurrent `/evaluate` calls per metric provider (semaphore permits). |
| `metric-evaluation.batch-size` | `METRIC_EVALUATION_BATCH_SIZE` | `100` | No | - | Number of EvalSummary records buffered before flushing to the analytics DB. |
| `metric-evaluation.per-result-timeout-ms` | `METRIC_EVAL_PER_RESULT_TIMEOUT_MS` | `150000` | No | - | Max wall time in milliseconds to wait for all metric futures on a single TestCaseRunResult before cancelling remaining futures and marking timed-out metric definitions as FAILED. |
| `metric-evaluation.retry.max-retries` | `METRIC_EVALUATION_RETRY_MAX_RETRIES` | `0` | No | - | Maximum retries per `/evaluate` call. `0` disables retry. |
| `metric-evaluation.retry.retry-delay-ms` | `METRIC_EVALUATION_RETRY_RETRY_DELAY_MS` | `1000` | No | - | Initial retry delay in milliseconds. |
| `metric-evaluation.retry.retry-backoff-multiplier` | `METRIC_EVALUATION_RETRY_RETRY_BACKOFF_MULTIPLIER` | `2.0` | No | - | Exponential backoff multiplier. Must be ≥ 1.0. |
| `metric-evaluation.retry.max-retry-delay-ms` | `METRIC_EVALUATION_RETRY_MAX_RETRY_DELAY_MS` | `60000` | No | - | Upper bound on retry delay in milliseconds. |

---

### 6.11 SSE Event Processing

Global, path-agnostic cap for SSE stream parsing. The per-path idle (inactivity) timeout — `requestTimeoutMs` on the evaluation path and `dial.components.core.try-out.read-timeout-ms` on the Try It Out path — bounds gaps between lines; this absolute cap bounds the total stream duration so a server that heartbeats forever still terminates. Shared by both streaming paths.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `sse-event-processing.max-total-duration-ms` | `SSE_EVENT_PROCESSING_MAX_TOTAL_DURATION_MS` | `3600000` | No | - | Absolute maximum wall-clock time in milliseconds to spend parsing a single SSE stream, regardless of activity. Crossing it stops parsing with `TIMEOUT` and returns the events accumulated so far. Set high (default 1 hour) so it acts as a safety ceiling, not a working timeout. Minimum `1000`. |

### 6.12 Analytics Run Comparison

Bound for `GET /api/v1/analytics/metric-scores/comparison`, which recomputes metric-score statistics over only the eval-summary rows two runs have in common and returns the ids of the rows that did **not** match, so a client can reproduce that population by excluding them.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `analytics.comparison.max-unmatched-rows` | `ANALYTICS_COMPARISON_MAX_UNMATCHED_ROWS` | `5000` | No | - | Maximum number of non-matching eval-summary rows a single run comparison may report **per run**; exceeding it fails the request with HTTP 409 naming both the count and this limit. Bounds the returned exclusion id list, the `IN` bind count (an overflow of the database parameter ceiling would otherwise surface as HTTP 500) and the worst-case response size — about 0.35 MB at the default, and reached only at *low* overlap, since two runs that match completely report an empty exclusion list. Minimum `1`. |

### 6.13 JSONata Evaluation

Runtime bounds applied to every JSONata expression evaluation (request-template body evaluation and response-column/condition evaluation) via `Frame.setRuntimeBounds`, protecting worker threads from a runaway or unbounded-recursion JSONata expression.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `jsonata.evaluation-timeout-ms` | `JSONATA_EVALUATION_TIMEOUT_MS` | `10000` | No | - | Maximum wall-clock time in milliseconds a single JSONata expression evaluation may run before it is aborted. Minimum `1`. |
| `jsonata.max-recursion-depth` | `JSONATA_MAX_RECURSION_DEPTH` | `1000` | No | - | Maximum call-stack recursion depth a single JSONata expression evaluation may reach before it is aborted. Minimum `1`. |

### 6.14 Analytics Run Pass-Count Reconciliation

A scheduled job that records the pass counts missing for `COMPLETED` runs (records whose write failed, runs completed before records existed, and runs that received a newer computation through the eval-summary write API). It runs on every instance without a lock; the insert is idempotent.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `analytics.run-pass-counts.reconciliation.enabled` | `ANALYTICS_RUN_PASS_COUNTS_RECONCILIATION_ENABLED` | `true` | No | - | Whether the reconciliation job runs. When `false` every scheduled pass is a no-op. |
| `analytics.run-pass-counts.reconciliation.initial-delay-ms` | `ANALYTICS_RUN_PASS_COUNTS_RECONCILIATION_INITIAL_DELAY_MS` | `60000` | No | `analytics.run-pass-counts.reconciliation.enabled=true` | Delay in milliseconds between application startup and the first pass. Minimum `0`. |
| `analytics.run-pass-counts.reconciliation.interval-ms` | `ANALYTICS_RUN_PASS_COUNTS_RECONCILIATION_INTERVAL_MS` | `3600000` | No | `analytics.run-pass-counts.reconciliation.enabled=true` | Delay in milliseconds between the end of one pass and the start of the next (1 hour). Minimum `1`. |
| `analytics.run-pass-counts.reconciliation.batch-size` | `ANALYTICS_RUN_PASS_COUNTS_RECONCILIATION_BATCH_SIZE` | `500` | No | `analytics.run-pass-counts.reconciliation.enabled=true` | Number of `COMPLETED` runs handled per batch (one meta read page and one analytics transaction). Minimum `1`. |
| `analytics.run-pass-counts.reconciliation.min-computation-age-ms` | `ANALYTICS_RUN_PASS_COUNTS_RECONCILIATION_MIN_COMPUTATION_AGE_MS` | `600000` | No | `analytics.run-pass-counts.reconciliation.enabled=true` | Minimum age in milliseconds of a run's latest computation before it is recorded (10 minutes). Younger computations are left for a later pass so that a computation still being written through the eval-summary write API is not recorded half-way; a record is never updated. Minimum `0`. |

---

## 7. Data Management

### 7.1 Pagination

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `pagination.default-size` | `PAGINATION_DEFAULT_SIZE` | `100` | No | - | Default `size` applied to list endpoints when the client does not supply one. |
| `pagination.max-size` | `PAGINATION_MAX_SIZE` | `1000` | No | - | Upper bound on `size`. Requests above this are rejected with HTTP 400. |

On list endpoints, missing `page` defaults to `0` and missing `size` to `pagination.default-size`. `size` is validated to be within `[1, pagination.max-size]`.

### 7.2 CSV Export

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `csv.export.page-size` | `CSV_EXPORT_PAGE_SIZE` | `500` | No | - | Page size used for iterative database fetches when streaming a CSV export. Capped by `pagination.max-size`. |

### 7.3 CSV Import

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `csv.import.max-file-size` | `CSV_IMPORT_MAX_FILE_SIZE` | `10MB` | No | - | Maximum CSV file size. Parsed via Spring's `DataSize` support; use a value with unit (`10MB`, `1GB`). |
| `csv.import.max-rows` | `CSV_IMPORT_MAX_ROWS` | `100000` | No | - | Maximum number of rows accepted per import. |
| `csv.import.batch-size` | `CSV_IMPORT_BATCH_SIZE` | `1000` | No | - | Number of rows inserted per JDBC batch. |
| `csv.import.zip.max-entries` | `CSV_IMPORT_ZIP_MAX_ENTRIES` | `1000` | No | - | Maximum number of entries a test-case ZIP archive import may contain. Archives over this limit are rejected with HTTP 400 before any file is written. |
| `csv.import.zip.max-total-uncompressed-size` | `CSV_IMPORT_ZIP_MAX_TOTAL_UNCOMPRESSED_SIZE` | `1GB` | No | - | Maximum total uncompressed size of a test-case ZIP archive import, judged from entry headers and enforced again on the bytes actually read. Archives over this limit are rejected with HTTP 400. |
| `csv.import.zip.max-manifest-size` | `CSV_IMPORT_ZIP_MAX_MANIFEST_SIZE` | `1MB` | No | - | Maximum size of a test-case ZIP archive's `manifest.json`, judged from its entry header and enforced again on the bytes actually read. Archives whose manifest exceeds it are rejected with HTTP 400. |

### 7.4 Validation

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `validation.max-warnings-per-case` | `VALIDATION_MAX_WARNINGS_PER_CASE` | `5` | No | - | Maximum validation warnings stored per test case. |
| `validation.revalidation.batch-size` | `VALIDATION_REVALIDATION_BATCH_SIZE` | `500` | No | - | Batch size used by async revalidation. |
| `validation.revalidation.timeout-minutes` | `VALIDATION_REVALIDATION_TIMEOUT_MINUTES` | `5` | No | - | Upper bound on revalidation task runtime, in minutes. |
| `validation.max-template-size-bytes` | `VALIDATION_MAX_TEMPLATE_SIZE_BYTES` | `65536` | No | - | Maximum serialized size of `requestTemplate` or `requestTemplateOverride` (64 KB). |
| `validation.max-bindings-count` | `VALIDATION_MAX_BINDINGS_COUNT` | `64` | No | - | Maximum number of `inputBindings` or `inputBindingsOverride` entries. |

#### Fixed (non-configurable) limits

The following limits are enforced via Bean Validation (`@Size`) in DTOs and controllers and are not tunable at runtime: list endpoints accept at most 32 `filter` parameters and 32 `sort` parameters; `TestCasesDefinitionDto.factFields` accepts at most 128 elements; CSV delimiter must be a single ASCII character.

### 7.5 Test Case Batch

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `test-case.batch.max-items` | `TEST_CASE_BATCH_MAX_ITEMS` | `256` | No | - | Maximum number of items accepted per batch PUT or PATCH request on the test cases endpoint. |
| `test-case.bulk.max-operations` | `TEST_CASE_BULK_MAX_OPERATIONS` | `512` | No | - | Maximum combined count of `bulkOperations` + `itemOperations` accepted per `PATCH /test-cases:bulk` request. Must be ≥ `test-case.bulk.max-item-operations`. |
| `test-case.bulk.max-ids-per-selector` | `TEST_CASE_BULK_MAX_IDS_PER_SELECTOR` | `10000` | No | - | Maximum `selector.ids.length` per bulk operation. Also enforced as the upper bound on the id-set materialised from a `filter` selector. |
| `test-case.bulk.max-item-operations` | `TEST_CASE_BULK_MAX_ITEM_OPERATIONS` | `500` | No | - | Maximum number of heterogeneous per-row operations (`itemOperations`) accepted per `PATCH /test-cases:bulk` request. |
| `test-case.bulk.max-delete-ids` | `TEST_CASE_BULK_MAX_DELETE_IDS` | `10000` | No | - | Maximum number of IDs accepted in a single bulk-delete-by-IDs request (`DELETE /test-cases:bulk`). |
| `test-case.multi-turn.max-turns` | `TEST_CASE_MULTI_TURN_MAX_TURNS` | `30` | No | - | Maximum number of turns a multi-turn test case (`multiTurnData`) may carry. A case exceeding this cap is persisted but marked `is_valid=false` with an invalidating warning (not rejected), so it is excluded from runnable selection. |

---

## 8. Observability

### 8.1 Grafana Integration

Optional Grafana Explore deep link generation. When enabled, API responses include ready-to-click URLs that open traces in Grafana Tempo. Feature is disabled by default (empty `base-url`).

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `app.grafana.base-url` | `GRAFANA_BASE_URL` | - | Recommended | - | Grafana base URL (e.g. `http://grafana:3000`). When blank or absent, deep link generation is disabled and no URL fields appear in responses. |
| `app.grafana.tempo-datasource-uid` | `GRAFANA_TEMPO_DATASOURCE_UID` | `tempo` | Conditional | `app.grafana.base-url is set` | Grafana Tempo datasource UID as configured in Grafana's datasource settings. |
| `app.grafana.org-id` | `GRAFANA_ORG_ID` | `1` | Conditional | `app.grafana.base-url is set` | Grafana organization ID used in Explore URLs. Required for multi-org Grafana deployments. |

When enabled, the following response fields are populated with deep-link URLs:

- `ExecutionInfoResponseDto.grafanaTraceUrl` — Grafana Explore URL for a single test case trace.
- `TryItOutResponseDto.grafanaTraceUrl` — Grafana Explore URL for a try-it-out trace.
- `TestSuiteRunResponseDto.grafanaExploreUrl` — Grafana Explore TraceQL URL for all traces in a run (populated only once the run has started).

### 8.2 OpenTelemetry

Read by the OpenTelemetry Spring Boot starter. The SDK is disabled by default; enable it to export traces, logs and metrics over OTLP.

| Property | Environment Variable | Default | Required | Applied when | Description |
|---|---|---|---|---|---|
| `otel.sdk.disabled` | `OTEL_SDK_DISABLED` | `true` | No | - | Disables the OpenTelemetry SDK. Set `false` to emit telemetry. |
| `otel.service.name` | `OTEL_SERVICE_NAME` | `ai-dial-evaluation-framework` | No | `otel.sdk.disabled=false` | `service.name` resource attribute on all exported telemetry. |
| `otel.exporter.otlp.endpoint` | `OTEL_EXPORTER_OTLP_ENDPOINT` | `http://localhost:4318` | Recommended | `otel.sdk.disabled=false` | OTLP collector endpoint. Override with the real collector address when the SDK is enabled. |
| `otel.exporter.otlp.protocol` | `OTEL_EXPORTER_OTLP_PROTOCOL` | `http/protobuf` | No | `otel.sdk.disabled=false` | OTLP transport: `http/protobuf` or `grpc`. |
| `otel.logs.exporter` | `OTEL_LOGS_EXPORTER` | `otlp` | No | `otel.sdk.disabled=false` | Log exporter (`otlp` or `none`). |
| `otel.traces.exporter` | `OTEL_TRACES_EXPORTER` | `otlp` | No | `otel.sdk.disabled=false` | Trace exporter (`otlp` or `none`). |
| `otel.metrics.exporter` | `OTEL_METRICS_EXPORTER` | `otlp` | No | `otel.sdk.disabled=false` | Metric exporter (`otlp` or `none`). |

---

## 9. Notes

### Docker run example

```bash
docker run -d \
  -p 8080:8080 \
  -e DIAL_EF_API_KEY=<your-dial-api-key> \
  -e POSTGRES_META_DATASOURCE_URL=jdbc:postgresql://db:5432/evaluation_db \
  -e POSTGRES_META_DATASOURCE_USERNAME=app_user \
  -e POSTGRES_META_DATASOURCE_PASSWORD=<secret> \
  -e POSTGRES_ANALYTICS_DATASOURCE_URL=jdbc:postgresql://db:5432/evaluation_analytics_db \
  -e POSTGRES_ANALYTICS_DATASOURCE_USERNAME=app_user \
  -e POSTGRES_ANALYTICS_DATASOURCE_PASSWORD=<secret> \
  -v /path/to/logging.levels.json:/app/log-config/logging.levels.json:ro \
  ai-dial-admin-evaluation-framework-backend
```

### Production deployment reminders

- **Always override** `postgres.meta.datasource.password`, `postgres.analytics.datasource.password`, `postgres.meta.datasource.url`, and `postgres.analytics.datasource.url` — the stock defaults are for local development only.
- **Always set** `DIAL_EF_API_KEY`; the application refuses to boot without it.
- **Enable metric provider sync** in every environment that needs metric declarations kept in sync with a metric provider service: set `METRIC_PROVIDERS_SYNC_ENABLED=true` and a `METRIC_PROVIDERS_SYNC_CRON` expression for recurring sync (without it, sync runs only once at startup). The default (`false`) is intended for local development only.
- **Point each enabled provider entry at a real service.** The stock `extra` entry is disabled (`METRIC_PROVIDERS_EXTRA_ENABLED=false`) and points at `http://localhost:8087`; set `METRIC_PROVIDERS_EXTRA_BASE_URL` before flipping it to `true`.
- JDBC query parameters (`connection-params`) have sensible defaults in `application.yml`; override only when the database requires additional driver options (e.g. `sslmode=require`).
- When enabling Azure AD authentication for PostgreSQL, verify the managed identity assigned to the pod has been granted the relevant database role before rolling the deployment.
