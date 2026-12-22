package com.epam.aidial.evaluation.runner.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpTransportException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("McpProtocolVersionFallbackResolver")
class McpProtocolVersionFallbackResolverTest {

    private static final List<String> OFFERED = List.of("2025-03-26", "2025-06-18", "2025-11-25");
    private static final String REJECTED = "2025-11-25";

    private final McpProtocolVersionFallbackResolver resolver = new McpProtocolVersionFallbackResolver();

    private static McpTransportException badRequest(String body) {
        return new McpTransportException("Server returned Status code:400 body: " + body);
    }

    @Test
    @DisplayName("400 with supported list picks the newest version the SDK also offers")
    void picksNewestCommonVersion() {
        final McpTransportException error = badRequest(
                "{\"error\":{\"data\":{\"supported\":[\"2025-03-26\",\"2024-11-05\",\"2025-06-18\",\"2025-11-25\"],"
                        + "\"requested\":\"2025-11-25\"}}}");

        assertThat(resolver.resolve(error, OFFERED, REJECTED)).contains("2025-06-18");
    }

    @Test
    @DisplayName("Transport exception nested in the cause chain is found")
    void findsExceptionInCauseChain() {
        RuntimeException wrapper = new RuntimeException(
                "Client failed to initialize by explicit API call", badRequest("{\"supported\":[\"2025-03-26\"]}"));

        assertThat(resolver.resolve(wrapper, OFFERED, REJECTED)).contains("2025-03-26");
    }

    @Test
    @DisplayName("The version that was just rejected is never chosen")
    void neverReturnsRejectedVersion() {
        McpTransportException error = badRequest("{\"supported\":[\"2025-11-25\"]}");

        assertThat(resolver.resolve(error, OFFERED, REJECTED)).isEmpty();
    }

    @Test
    @DisplayName("No version in common yields no fallback")
    void noCommonVersionYieldsEmpty() {
        McpTransportException error = badRequest("{\"supported\":[\"2024-01-01\"]}");

        assertThat(resolver.resolve(error, OFFERED, REJECTED)).isEmpty();
    }

    @Test
    @DisplayName("400 without a supported list yields no fallback")
    void missingSupportedListYieldsEmpty() {
        assertThat(resolver.resolve(badRequest("{\"error\":\"bad\"}"), OFFERED, REJECTED))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 500})
    @DisplayName("Non-400 failures (401, 403, 500) yield no fallback even with a supported list")
    void otherStatusYieldsEmpty(int status) {
        final McpTransportException error =
                new McpTransportException("Status code:" + status + " {\"supported\":[\"2025-03-26\"]}");

        assertThat(resolver.resolve(error, OFFERED, REJECTED)).isEmpty();
    }

    @Test
    @DisplayName("Exceptions that are not transport exceptions yield no fallback")
    void nonTransportExceptionYieldsEmpty() {
        RuntimeException error = new IllegalStateException("Status code:400 {\"supported\":[\"2025-03-26\"]}");

        assertThat(resolver.resolve(error, OFFERED, REJECTED)).isEmpty();
    }
}
