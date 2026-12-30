package com.epam.aidial.evaluation.web.controller;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.service.domain.MetricSetCloneService;
import com.epam.aidial.evaluation.service.domain.MetricSetService;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetCloneRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetDependentSuiteDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetPublishRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.web.pagination.FilterParam;
import com.epam.aidial.evaluation.web.pagination.PaginationParamResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@LogExecution
@Validated
@RequestMapping("/api/v1/metric-sets")
@RequiredArgsConstructor
@Tag(
        name = "Metric Sets",
        description = "Metric Set management endpoints — named, shareable groups of metric definitions")
public class MetricSetController {

    private final MetricSetService metricSetService;
    private final MetricSetCloneService metricSetCloneService;
    private final PaginationParamResolver paginationParamResolver;

    @GetMapping
    @Operation(
            summary = "Get all metric sets",
            description = "Retrieves the PUBLIC metric sets with pagination. PRIVATE sets are reachable by id only.")
    @ApiResponse(
            responseCode = "200",
            description = "Metric sets retrieved successfully",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = PageResponseDto.class)))
    public PageResponseDto<MetricSetResponseDto> getAll(
            @Parameter(description = "Page number") @RequestParam(required = false) Integer page,
            @Parameter(description = "Page size") @RequestParam(required = false) Integer size,
            @Parameter(description = "Sort keys")
                    @RequestParam(name = "sort", required = false)
                    @Size(max = ValidationConstants.MAX_LIST_SORT_PARAMS)
                    List<String> sort,
            @Parameter(description = "Filter conditions") @FilterParam List<String> filter,
            @Parameter(description = "When true, includes totalElements and totalPages. Default: false.")
                    @RequestParam(defaultValue = "false")
                    boolean includeTotalCount) {

        final int resolvedPage = paginationParamResolver.resolvePage(page);
        final int resolvedSize = paginationParamResolver.resolveSize(size);
        return metricSetService.getAll(resolvedPage, resolvedSize, sort, filter, includeTotalCount);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a metric set by ID", description = "Retrieves a PUBLIC or PRIVATE metric set by id")
    @ApiResponse(
            responseCode = "200",
            description = "Metric set found",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MetricSetResponseDto.class)))
    @ApiResponse(responseCode = "404", description = "Metric set not found")
    public ResponseEntity<MetricSetResponseDto> getById(
            @Parameter(description = "Metric set ID") @PathVariable UUID id) {

        final MetricSetResponseDto dto = metricSetService.getById(id);
        return ResponseEntity.ok().eTag(etag(dto.getVersion())).body(dto);
    }

    @GetMapping("/{id}/test-suites")
    @Operation(
            summary = "List test suites a metric set is attached to",
            description = "Returns the id, name, and description of every test suite the set is attached to. An"
                    + " empty array means the set has no dependent suites.")
    @ApiResponse(
            responseCode = "200",
            description = "Dependent test suites retrieved",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = MetricSetDependentSuiteDto.class))))
    @ApiResponse(responseCode = "404", description = "Metric set not found")
    public List<MetricSetDependentSuiteDto> getDependentSuites(
            @Parameter(description = "Metric set ID") @PathVariable UUID id) {

        return metricSetService.getDependentSuites(id);
    }

    @PostMapping
    @Operation(
            summary = "Create a new metric set",
            description = "Creates a metric set. Visibility is required and is changed later only via"
                    + " POST /api/v1/metric-sets/{id}/publish. PUBLIC"
                    + " sets stand on their own (forbid `bindToSuiteId`); PRIVATE sets require `bindToSuiteId` and"
                    + " are attached to that suite in the same transaction.")
    @ApiResponse(
            responseCode = "201",
            description = "Metric set created successfully",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MetricSetResponseDto.class)))
    @ApiResponse(
            responseCode = "400",
            description = "Invalid request body — includes PRIVATE_METRIC_SET_REQUIRES_SUITE_BINDING /"
                    + " PUBLIC_METRIC_SET_FORBIDS_SUITE_BINDING")
    @ApiResponse(responseCode = "404", description = "Target suite not found")
    @ApiResponse(
            responseCode = "409",
            description = "A PUBLIC set with this name exists (UNIQUE_CONSTRAINT_VIOLATION), or the target suite"
                    + " already has a private set (SUITE_ALREADY_HAS_PRIVATE_METRIC_SET)")
    public ResponseEntity<MetricSetResponseDto> create(
            @Valid @RequestBody MetricSetRequestDto requestDto, @AuthenticationPrincipal Jwt jwt) {

        final MetricSetResponseDto dto = metricSetService.create(requestDto, jwt);
        return ResponseEntity.status(HttpStatus.CREATED)
                .eTag(etag(dto.getVersion()))
                .body(dto);
    }

    @PostMapping("/{id}/clone")
    @Operation(
            summary = "Clone a metric set",
            description = "Copies the set and its metrics (fresh ids) into a new PUBLIC set; `name` is derived as"
                    + " \"<source> (clone)\" when omitted. With `bindToSuiteId` no set is created: the metrics are"
                    + " copied into that suite's private set (created when missing) and that set is returned. The"
                    + " source is never modified. An empty body is valid. Metrics that reference test-suite files"
                    + " (@ef/suites/...) cannot be copied into a PUBLIC set, nor into a suite other than the one owning"
                    + " the files.")
    @ApiResponse(
            responseCode = "201",
            description = "Metric set cloned successfully",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MetricSetResponseDto.class)))
    @ApiResponse(responseCode = "400", description = "Validation error (name or description too long)")
    @ApiResponse(responseCode = "404", description = "Source metric set or target suite not found")
    @ApiResponse(
            responseCode = "409",
            description = "A PUBLIC set with the resolved name exists, a metric name collides with the target"
                    + " suite's other sets (METRIC_NAME_COLLISION), or a metric references test-suite files"
                    + " (SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET)")
    public ResponseEntity<MetricSetResponseDto> clone(
            @Parameter(description = "Source metric set ID") @PathVariable UUID id,
            @Valid @RequestBody(required = false) MetricSetCloneRequestDto requestDto,
            @AuthenticationPrincipal Jwt jwt) {

        final MetricSetCloneRequestDto effective = requestDto != null ? requestDto : new MetricSetCloneRequestDto();
        final MetricSetResponseDto dto = metricSetCloneService.cloneSet(id, effective, jwt);
        return ResponseEntity.status(HttpStatus.CREATED)
                .eTag(etag(dto.getVersion()))
                .body(dto);
    }

    @PutMapping("/{id}")
    @Operation(
            summary = "Update a metric set",
            description = "Updates name and description. Requires an If-Match header with the current version for"
                    + " optimistic locking. The `visibility` field is ignored — use POST"
                    + " /api/v1/metric-sets/{id}/publish. Metrics are edited through"
                    + " /api/v1/metric-sets/{id}/metric-definitions.")
    @ApiResponse(
            responseCode = "200",
            description = "Metric set updated successfully",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MetricSetResponseDto.class)))
    @ApiResponse(responseCode = "400", description = "Invalid request body or missing If-Match")
    @ApiResponse(responseCode = "404", description = "Metric set not found")
    @ApiResponse(responseCode = "409", description = "Version conflict (VERSION_CONFLICT) or name already in use")
    public ResponseEntity<MetricSetResponseDto> update(
            @Parameter(description = "Metric set ID") @PathVariable UUID id,
            @Parameter(description = "Current version (from ETag) for optimistic locking")
                    @RequestHeader(value = "If-Match", required = true)
                    String ifMatch,
            @Valid @RequestBody MetricSetRequestDto requestDto) {

        final MetricSetResponseDto dto = metricSetService.update(id, requestDto, parseVersion(ifMatch));
        return ResponseEntity.ok().eTag(etag(dto.getVersion())).body(dto);
    }

    @DeleteMapping("/{id}")
    @Operation(
            summary = "Delete a metric set",
            description = "Deletes the set and its metric definitions. A PUBLIC set attached to any suite is"
                    + " rejected with 409; a PRIVATE set is detached from its suite and deleted with its metrics,"
                    + " and the suite's version is bumped.")
    @ApiResponse(responseCode = "204", description = "Metric set deleted successfully")
    @ApiResponse(responseCode = "404", description = "Metric set not found")
    @ApiResponse(responseCode = "409", description = "PUBLIC set is attached to one or more test suites")
    public ResponseEntity<Void> delete(@Parameter(description = "Metric set ID") @PathVariable UUID id) {

        metricSetService.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/publish")
    @Operation(
            summary = "Publish a metric set",
            description = "Promotes the set to PUBLIC and optionally sets its name and description in one atomic"
                    + " operation. When the set is already PUBLIC and nothing changes the call is a no-op. A set whose"
                    + " metrics reference test-suite files (@ef/suites/...) cannot be published: suite files are"
                    + " deleted with their suite.")
    @ApiResponse(
            responseCode = "200",
            description = "Metric set published (or already PUBLIC — no-op)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MetricSetResponseDto.class)))
    @ApiResponse(
            responseCode = "400",
            description = "Validation error (name or description too long), or the owning suite already has the"
                    + " maximum number of PUBLIC sets attached")
    @ApiResponse(responseCode = "404", description = "Metric set not found")
    @ApiResponse(
            responseCode = "409",
            description = "Duplicate name (UNIQUE_CONSTRAINT_VIOLATION), or a metric references test-suite files"
                    + " (SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET)")
    public ResponseEntity<MetricSetResponseDto> publish(
            @Parameter(description = "Metric set ID") @PathVariable UUID id,
            @Valid @RequestBody MetricSetPublishRequestDto requestDto) {

        final MetricSetResponseDto dto = metricSetService.publish(id, requestDto);
        return ResponseEntity.ok().eTag(etag(dto.getVersion())).body(dto);
    }

    private static String etag(Long version) {
        if (version == null) {
            return null;
        }
        return "\"" + version + "\"";
    }

    private static Long parseVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ValidationException("If-Match header is required for update");
        }
        final String trimmed = ifMatch.trim().replaceAll("^\"|\"$", "");
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            throw new ValidationException("If-Match must be a version number (or quoted version), got: " + ifMatch);
        }
    }
}
