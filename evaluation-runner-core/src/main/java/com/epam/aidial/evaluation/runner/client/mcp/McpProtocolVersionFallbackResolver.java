package com.epam.aidial.evaluation.runner.client.mcp;

import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import io.modelcontextprotocol.spec.McpTransportException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Decides which MCP protocol version to retry {@code initialize} with after a server rejected the
 * newest version the SDK offers.
 *
 * <p>The SDK puts its newest protocol version into the {@code MCP-Protocol-Version} header of the
 * very first {@code initialize} request, before any negotiation. A server that supports only older
 * versions answers HTTP 400 and lists what it accepts in the body
 * ({@code {"error":{"data":{"supported":["2025-03-26"],...}}}}). The SDK keeps the response body only
 * in the exception message, so the list is parsed from the text.
 */
@Component
@LogExecution
public class McpProtocolVersionFallbackResolver {

    /** How the SDK's {@code McpTransportException} message marks an HTTP 400 response. */
    private static final String SDK_BAD_REQUEST_MARKER = "Status code:400";

    private static final Pattern SUPPORTED_VERSIONS = Pattern.compile("\"supported\"\\s*:\\s*\\[([^\\]]*)]");
    private static final Pattern QUOTED_STRING = Pattern.compile("\"([^\"]+)\"");

    /**
     * @param error the failure of the first {@code initialize} attempt
     * @param offered versions the SDK offered in that attempt
     * @param rejected the version that was just rejected
     * @return the newest version that the server lists, the SDK also offers and that was not just
     *     rejected; empty when the failure is not a 400 with a {@code supported} list or nothing is in common
     */
    public Optional<String> resolve(Throwable error, Collection<String> offered, String rejected) {
        for (Throwable current = error; current != null; current = nextCause(current)) {
            if (current instanceof McpTransportException && isBadRequest(current.getMessage())) {
                return pickFallback(current.getMessage(), offered, rejected);
            }
        }
        return Optional.empty();
    }

    private static Throwable nextCause(Throwable current) {
        final Throwable cause = current.getCause();
        return cause == current ? null : cause;
    }

    private static boolean isBadRequest(String message) {
        return message != null && message.contains(SDK_BAD_REQUEST_MARKER);
    }

    private static Optional<String> pickFallback(String message, Collection<String> offered, String rejected) {
        // Dates in YYYY-MM-DD form sort correctly as strings.
        return parseSupportedVersions(message).stream()
                .filter(offered::contains)
                .filter(version -> !version.equals(rejected))
                .max(String::compareTo);
    }

    private static List<String> parseSupportedVersions(String message) {
        final List<String> versions = new ArrayList<>();
        final Matcher list = SUPPORTED_VERSIONS.matcher(message);
        if (list.find()) {
            final Matcher value = QUOTED_STRING.matcher(list.group(1));
            while (value.find()) {
                versions.add(value.group(1));
            }
        }
        return versions;
    }
}
