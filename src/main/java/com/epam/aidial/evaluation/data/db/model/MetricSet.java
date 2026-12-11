package com.epam.aidial.evaluation.data.db.model;

import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A named, shareable group of test suite metric definitions. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricSet {

    private UUID id;
    private String name;
    private String description;
    private MetricSetVisibility visibility;
    private Long version;
    private String createdBy;
    private Long createdAt;
    private Long updatedAt;
}
