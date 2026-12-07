package com.epam.aidial.evaluation.runner.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.stream.Collectors;

public enum SuiteType {
    DEPLOYMENT("DEPLOYMENT"),
    MCP_TOOL("MCP_TOOL"),
    ROUTE("ROUTE");

    private final String value;

    SuiteType(String value) {
        this.value = value;
    }

    /** True for suites that drive an HTTP request chain (DEPLOYMENT and ROUTE); false for MCP_TOOL. */
    public boolean isHttp() {
        return this == DEPLOYMENT || this == ROUTE;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static SuiteType fromValue(String value) {
        return Arrays.stream(values())
                .filter(t -> t.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid suite type: " + value + ". Valid values: "
                        + Arrays.stream(values()).map(SuiteType::getValue).collect(Collectors.joining(", "))));
    }
}
