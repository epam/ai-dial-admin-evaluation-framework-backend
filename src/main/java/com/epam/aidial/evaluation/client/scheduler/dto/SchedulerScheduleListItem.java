package com.epam.aidial.evaluation.client.scheduler.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Summary row of the scheduler's schedule list. Unlike {@link SchedulerScheduleResponse} it carries no
 * {@code properties}, so the run configuration is not available from it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
public class SchedulerScheduleListItem {

    private String id;
    private String displayName;
    private String serviceId;
    private String description;
    private Instant nextRunTime;
    private JsonNode trigger;
    private String timezone;
    private Boolean isDeleted;
    private String createdBy;
    private Instant createdAt;
    private Instant updatedAt;
}
