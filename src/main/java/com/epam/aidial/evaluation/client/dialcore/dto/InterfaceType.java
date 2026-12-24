package com.epam.aidial.evaluation.client.dialcore.dto;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Collectors;

public enum InterfaceType {
    CHAT("chat"),
    EMBEDDING("embedding"),
    MCP("mcp"),
    CUSTOM_UI("custom_ui"),
    OPEN_AI_CHAT_COMPLETIONS("openaiChatCompletions"),
    OPEN_AI_RESPONSES("openaiResponses"),
    OPEN_AI_EMBEDDINGS("openaiEmbeddings"),
    ANTHROPIC_MESSAGES("anthropicMessages"),
    TYPESAFE_SYSTEM_ONE("typesafeSystemOne"),
    OPEN_AI_DECISIONS("openaiDecisions"),
    GEMINI_DECISIONS("geminiDecisions");

    private final String value;

    InterfaceType(String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    /**
     * Non-throwing lookup by wire value; the single source of truth for both the strict
     * {@link #fromValue} (user input) and lenient parsing of DIAL Core responses.
     */
    public static Optional<InterfaceType> findByValue(String value) {
        return Arrays.stream(values()).filter(t -> t.value.equals(value)).findFirst();
    }

    /** Strict parse of user-supplied input; rejects unknown values. */
    public static InterfaceType fromValue(String value) {
        return findByValue(value)
                .orElseThrow(() -> new IllegalArgumentException("Invalid interface type: " + value + ". Valid values: "
                        + Arrays.stream(values()).map(InterfaceType::getValue).collect(Collectors.joining(", "))));
    }
}
