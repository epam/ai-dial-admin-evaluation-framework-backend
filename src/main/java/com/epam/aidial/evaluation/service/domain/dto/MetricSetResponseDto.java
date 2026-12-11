package com.epam.aidial.evaluation.service.domain.dto;

import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricSetResponseDto {

    @Schema(example = "550e8400-e29b-41d4-a716-446655440000")
    private UUID id;

    @Schema(example = "RAG quality")
    private String name;

    @Schema(example = "Faithfulness and answer relevance metrics for RAG applications")
    private String description;

    @Schema(example = "PUBLIC")
    private MetricSetVisibility visibility;

    @Schema(example = "1")
    private Long version;

    @Schema(example = "maintainer@example.com")
    private String createdBy;

    @Schema(example = "1704067200000")
    private Long createdAt;

    @Schema(example = "1704067200000")
    private Long updatedAt;
}
