package com.epam.aidial.evaluation.runner.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.runner.util.CallerCredential;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("McpToolInvoker — protocol version fallback against a strict server")
class McpToolInvokerProtocolFallbackTest {

    private static final String OLD_VERSION = "2025-03-26";

    private HttpServer server;
    private final List<String> postedVersions = new CopyOnWriteArrayList<>();
    private volatile int forcedInitializeStatus;
    private McpToolInvoker invoker;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/toolset/strict/mcp", this::handle);
        server.start();

        McpClientConfiguration config = mock(McpClientConfiguration.class);
        when(config.getMcpProxyBaseUrl())
                .thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
        when(config.getConnectTimeoutMs()).thenReturn(2000);
        when(config.getReadTimeoutMs()).thenReturn(5000);
        invoker = new McpToolInvoker(config, new McpProtocolVersionFallbackResolver());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    @DisplayName("Server accepting only an older version: initialize is retried once and tools are listed")
    void retriesInitializeWithServerVersion() {
        List<McpSchema.Tool> tools =
                invoker.listTools("strict", CallerCredential.bearer("t"), McpTransport.STREAMABLE_HTTP);

        assertThat(tools).extracting(McpSchema.Tool::name).containsExactly("web_search");
        assertThat(postedVersions.getFirst()).isNotEqualTo(OLD_VERSION);
        assertThat(postedVersions).contains(OLD_VERSION);
        assertThat(postedVersions.stream().filter(v -> !v.equals(OLD_VERSION)).count())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("401 on initialize is not retried and is reported as an MCP error")
    void doesNotRetryOnUnauthorized() {
        forcedInitializeStatus = 401;

        assertThatThrownBy(
                        () -> invoker.listTools("strict", CallerCredential.bearer("t"), McpTransport.STREAMABLE_HTTP))
                .isInstanceOf(McpInvocationException.class);
        assertThat(postedVersions).hasSize(1);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String version = exchange.getRequestHeaders().getFirst("MCP-Protocol-Version");
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!"POST".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, "");
            return;
        }
        postedVersions.add(version == null ? "none" : version);
        if (body.contains("\"initialize\"")) {
            handleInitialize(exchange, version, body);
        } else if (body.contains("notifications/")) {
            respond(exchange, 202, "");
        } else {
            respondJson(
                    exchange,
                    rpcResult(body, "{\"tools\":[{\"name\":\"web_search\",\"inputSchema\":{\"type\":\"object\"}}]}"));
        }
    }

    private void handleInitialize(HttpExchange exchange, String version, String body) throws IOException {
        if (forcedInitializeStatus != 0) {
            respond(exchange, forcedInitializeStatus, "{\"error\":\"auth\"}");
        } else if (!OLD_VERSION.equals(version)) {
            respond(
                    exchange,
                    400,
                    "{\"error\":{\"code\":-32022,\"message\":\"Bad Request\",\"data\":{\"supported\":[\"" + OLD_VERSION
                            + "\"],\"requested\":\"" + version + "\"}},\"jsonrpc\":\"2.0\"}");
        } else {
            respondJson(
                    exchange,
                    rpcResult(
                            body,
                            "{\"protocolVersion\":\"" + OLD_VERSION
                                    + "\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"s\",\"version\":\"1\"}}"));
        }
    }

    private static String rpcResult(String requestBody, String result) {
        int start = requestBody.indexOf("\"id\":") + 5;
        int end = start;
        while (end < requestBody.length() && ",}".indexOf(requestBody.charAt(end)) < 0) {
            end++;
        }
        return "{\"jsonrpc\":\"2.0\",\"id\":"
                + requestBody.substring(start, end).trim() + ",\"result\":" + result + "}";
    }

    private static void respondJson(HttpExchange exchange, String json) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        respond(exchange, 200, json);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().putIfAbsent("Content-Type", List.of("application/json"));
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }
}
