package com.epam.aidial.evaluation.service.domain.dto;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricSetPublishRequestDto {

    @Size(max = ValidationConstants.MAX_METRIC_SET_NAME_LENGTH, message = "Name must be less than 256 characters")
    @Schema(
            description = "New display name for the published set; omit to keep the current name",
            example = "RAG quality")
    private String name;

    @Size(max = 2000, message = "Description must be less than 2000 characters")
    @Schema(
            description = "Description for the published set; omit to keep the current description",
            example = "Shared RAG quality metrics")
    private String description;
}
