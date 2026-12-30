package com.epam.aidial.evaluation.service.domain.dto;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricSetRequestDto {

    @NotBlank(message = "Name is required")
    @Size(max = ValidationConstants.MAX_METRIC_SET_NAME_LENGTH, message = "Name must be less than 256 characters")
    @Schema(example = "RAG quality")
    private String name;

    @Size(max = 2000, message = "Description must be less than 2000 characters")
    @Schema(example = "Faithfulness and answer relevance metrics for RAG applications")
    private String description;

    /** Required on create, ignored on update via PUT; changed only via the publish endpoint (PRIVATE to PUBLIC). */
    @Schema(
            description = "Catalogue visibility: PUBLIC sets appear in the list endpoint; PRIVATE sets belong to a"
                    + " single suite",
            example = "PUBLIC")
    private MetricSetVisibility visibility;

    /** Required on create when {@code visibility = PRIVATE}, forbidden when PUBLIC. */
    @Schema(
            description = "Target suite for atomic create-and-attach on PRIVATE set creation",
            example = "11111111-1111-1111-1111-111111111111")
    private UUID bindToSuiteId;
}
