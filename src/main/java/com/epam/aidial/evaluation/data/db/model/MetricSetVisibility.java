package com.epam.aidial.evaluation.data.db.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.stream.Collectors;

public enum MetricSetVisibility {
    PUBLIC("PUBLIC"),
    PRIVATE("PRIVATE");

    private final String value;

    MetricSetVisibility(String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static MetricSetVisibility fromValue(String value) {
        return Arrays.stream(values())
                .filter(t -> t.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid metric set visibility: " + value
                        + ". Valid values: "
                        + Arrays.stream(values())
                                .map(MetricSetVisibility::getValue)
                                .collect(Collectors.joining(", "))));
    }
}
