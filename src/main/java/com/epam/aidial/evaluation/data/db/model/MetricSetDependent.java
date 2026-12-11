package com.epam.aidial.evaluation.data.db.model;

import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A suite a Metric Set is attached to (lightweight projection of {@code test_suites}). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricSetDependent {

    private UUID id;
    private String name;
    private String description;
}
