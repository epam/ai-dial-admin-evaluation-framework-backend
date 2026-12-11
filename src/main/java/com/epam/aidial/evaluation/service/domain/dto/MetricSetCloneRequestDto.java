package com.epam.aidial.evaluation.service.domain.dto;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import io.swagger.v3.oas.annotations.media.Schema;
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
@Schema(description = "Optional overrides for cloning a Metric Set. An empty body is valid.")
public class MetricSetCloneRequestDto {

    @Size(max = ValidationConstants.MAX_METRIC_SET_NAME_LENGTH, message = "Name must be less than 256 characters")
    @Schema(
            description = "Name of the PUBLIC copy; derived as \"<source> (clone)\" when omitted. Ignored when"
                    + " bindToSuiteId is given.",
            example = "RAG quality (copy)")
    private String name;

    @Size(max = 2000, message = "Description must be less than 2000 characters")
    @Schema(
            description = "Description of the PUBLIC copy; copied from the source when omitted. Ignored when"
                    + " bindToSuiteId is given.",
            example = "Copy for experimentation")
    private String description;

    @Schema(
            description = "When given, no new set is created: the metrics are copied into this suite's private set"
                    + " (created when missing)",
            example = "11111111-1111-1111-1111-111111111111")
    private UUID bindToSuiteId;
}
