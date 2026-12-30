package com.epam.aidial.evaluation.service.domain.dto;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Replaces the PUBLIC Metric Sets attached to a suite; the suite's PRIVATE set is left untouched.")
public class TestSuiteMetricSetsRequestDto {

    /** One more than the PUBLIC cap: the list may also name the suite's own PRIVATE set (a no-op). */
    @NotNull(message = "metricSetIds is required")
    @Size(
            max = ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS + 1,
            message = "metricSetIds must contain at most 21 ids (20 PUBLIC sets plus the suite's private set)")
    @Schema(
            description = "Ids of the PUBLIC Metric Sets the suite should have attached (at most 20); an empty list"
                    + " detaches every PUBLIC set",
            example = "[\"11111111-1111-1111-1111-111111111111\"]")
    private List<@NotNull(message = "metricSetIds must not contain null") UUID> metricSetIds;
}
