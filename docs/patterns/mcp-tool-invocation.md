# MCP Tool Invocation (McpToolInvoker)

MCP toolsets and MCP-capable applications are invoked via DIAL Core's MCP proxy at `POST /v1/toolset/{name}/mcp`. `McpToolInvoker` (package `runner.client.mcp`, module `evaluation-runner-core`) creates a per-call `McpSyncClient` using the Java MCP SDK (`io.modelcontextprotocol.sdk:mcp-core`) with Streamable HTTP (or legacy SSE) transport. Each call creates a new client instance (URL differs per toolset). The caller's credential (bearer JWT or API key) is applied as exactly one header via `CallerCredential.headerName()`/`headerValue()` in the transport's `httpRequestCustomizer` builder hook.

- `callTool(String deploymentId, String toolName, Map<String, Object> arguments, CallerCredential credential, McpTransport transport)` → `CallToolResult`
- `listTools(String deploymentId, CallerCredential credential, McpTransport transport)` → `List<McpSchema.Tool>`
- Configuration: `McpClientProperties` (`dial.mcp.connect-timeout-ms`, `dial.mcp.read-timeout-ms`)
- Exceptions: `McpInvocationException` with status codes (502 connection error, 504 timeout)
- `McpRequestResolver` resolves `${{variable}}` placeholders in argument templates
- `McpResponseSerializer` serializes `CallToolResult` to JSON envelope for JSONata extraction

## Protocol-version fallback (streamable HTTP)

The SDK puts its newest protocol version in the `MCP-Protocol-Version` header of the very first `initialize` request, before any negotiation. A server that supports only older versions answers HTTP 400 with a body like `{"error":{"data":{"supported":["2025-03-26"],...}}}`, and the handshake fails (surfaced as `Client failed to initialize by explicit API call`). The same fix exists in DIAL Core's `McpClientUtils.withSyncClient` (ai-dial-core commit `46bc2031`).

`McpToolInvoker.openInitializedClient` handles it for both `callTool` and `listTools`:

1. Build the transport with SDK defaults and run `initialize`.
2. On failure, `McpProtocolVersionFallbackResolver.resolve` looks through the cause chain for an `McpTransportException` whose message contains `Status code:400` (the SDK keeps the response body only in the message) and parses the `"supported": [...]` list.
3. It picks the newest version that is in that list, is also offered by the SDK, and is not the one just rejected. No such version means no retry.
4. With a fallback, it logs INFO, builds a new transport with `supportedProtocolVersions(List.of(fallback))` and retries `initialize` exactly once. If the retry fails it logs WARN (exception last) and rethrows.

Not retried, rethrown as is: 401/403, a 400 without a `supported` list, no version in common, timeouts and I/O errors, and failures of the action itself (`callTool` / `listTools`). A client whose `initialize` failed is always closed. SSE transport is unchanged (no fallback).

Errors are still wrapped by `mapException` into `McpInvocationException` (502 `MCP_ERROR`, 502 `MCP_CONNECTION_ERROR`, 504 `MCP_TIMEOUT`). The invoker does not log them; `DefaultExceptionHandler` logs them at DEBUG only, so enable DEBUG on it to see the cause chain of a failed handshake.
