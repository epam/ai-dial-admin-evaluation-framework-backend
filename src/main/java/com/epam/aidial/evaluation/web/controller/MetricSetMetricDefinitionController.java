package com.epam.aidial.evaluation.web.controller;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.service.domain.MetricSetMetricDefinitionService;
import com.epam.aidial.evaluation.service.domain.dto.MetricDefinitionWriteResult;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.web.pagination.FilterParam;
import com.epam.aidial.evaluation.web.pagination.PaginationParamResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
@RequestMapping("/api/v1/metric-sets/{metricSetId}/metric-definitions")
@RequiredArgsConstructor
@Tag(name = "Metric Set Metric Definitions", description = "Manage the metric definitions inside a metric set")
public class MetricSetMetricDefinitionController {

    private static final String IF_MATCH_DESCRIPTION =
            "Optional current metric set version (ETag of GET /metric-sets/{id} or of the previous write);"
                    + " 409 VERSION_CONFLICT when it does not match";

    private final MetricSetMetricDefinitionService service;
    private final PaginationParamResolver paginationParamResolver;
    private final EntityVersionHeaders versionHeaders;

    @PostMapping
    @Operation(
            summary = "Create a metric definition in a metric set",
            description = "Adds a metric definition to the set. The client must supply metricDeclarationVersionId"
                    + " explicitly. The name must not exist in another set attached to any suite this set is"
                    + " attached to. A metric of a PUBLIC set must not reference EF-managed files (@ef/suites/... or @ef/datasets/...)."
                    + " Every write bumps the set version, returned as ETag; send it as If-Match on the next write"
                    + " to guard against concurrent edits.")
    @ApiResponse(
            responseCode = "201",
            description = "Metric definition created",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = TestSuiteMetricDefinitionResponseDto.class)))
    @ApiResponse(responseCode = "400", description = "Invalid request body")
    @ApiResponse(responseCode = "404", description = "Metric set or metric declaration version not found")
    @ApiResponse(
            responseCode = "409",
            description = "Duplicate name in the set (UNIQUE_CONSTRAINT_VIOLATION), a name collision with another"
                    + " set attached to a dependent suite (METRIC_NAME_COLLISION), a test-suite file reference in a"
                    + " PUBLIC set (FILE_REFERENCE_IN_SHARED_METRIC_SET), or a stale If-Match"
                    + " (VERSION_CONFLICT)")
    public ResponseEntity<TestSuiteMetricDefinitionResponseDto> create(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Parameter(description = IF_MATCH_DESCRIPTION) @RequestHeader(value = "If-Match", required = false)
                    String ifMatch,
            @Valid @RequestBody TestSuiteMetricDefinitionRequestDto dto) {
        final MetricDefinitionWriteResult result =
                service.create(metricSetId, dto, versionHeaders.parseOptionalIfMatch(ifMatch));
        return ResponseEntity.status(HttpStatus.CREATED)
                .eTag(versionHeaders.etag(result.metricSetVersion()))
                .body(result.metricDefinition());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a metric definition by ID", description = "Retrieves one metric definition of the set")
    @ApiResponse(
            responseCode = "200",
            description = "Metric definition found",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = TestSuiteMetricDefinitionResponseDto.class)))
    @ApiResponse(responseCode = "404", description = "Metric definition not found")
    public TestSuiteMetricDefinitionResponseDto getById(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Parameter(description = "Metric definition ID") @PathVariable UUID id) {
        return service.getById(metricSetId, id);
    }

    @GetMapping
    @Operation(
            summary = "List metric definitions of a metric set",
            description = "Lists the set's metric definitions with pagination, filtering, and sorting")
    @ApiResponse(
            responseCode = "200",
            description = "Metric definitions retrieved",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = PageResponseDto.class)))
    @ApiResponse(responseCode = "404", description = "Metric set not found")
    public PageResponseDto<TestSuiteMetricDefinitionResponseDto> list(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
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
        return service.list(metricSetId, resolvedPage, resolvedSize, sort, filter, includeTotalCount);
    }

    @PutMapping("/{id}")
    @Operation(
            summary = "Update a metric definition in a metric set",
            description = "Updates a metric definition. Removing or renaming a metric that a dependent suite's"
                    + " overall score references is rejected with METRIC_SET_METRIC_IN_USE. The set version is"
                    + " bumped and returned as ETag.")
    @ApiResponse(
            responseCode = "200",
            description = "Metric definition updated",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = TestSuiteMetricDefinitionResponseDto.class)))
    @ApiResponse(responseCode = "400", description = "Invalid request body")
    @ApiResponse(responseCode = "404", description = "Metric definition or metric declaration version not found")
    @ApiResponse(
            responseCode = "409",
            description = "Duplicate name, METRIC_NAME_COLLISION, METRIC_SET_METRIC_IN_USE,"
                    + " FILE_REFERENCE_IN_SHARED_METRIC_SET, or VERSION_CONFLICT")
    public ResponseEntity<TestSuiteMetricDefinitionResponseDto> update(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Parameter(description = "Metric definition ID") @PathVariable UUID id,
            @Parameter(description = IF_MATCH_DESCRIPTION) @RequestHeader(value = "If-Match", required = false)
                    String ifMatch,
            @Valid @RequestBody TestSuiteMetricDefinitionRequestDto dto) {
        final MetricDefinitionWriteResult result =
                service.update(metricSetId, id, dto, versionHeaders.parseOptionalIfMatch(ifMatch));
        return ResponseEntity.ok()
                .eTag(versionHeaders.etag(result.metricSetVersion()))
                .body(result.metricDefinition());
    }

    @DeleteMapping("/{id}")
    @Operation(
            summary = "Delete a metric definition from a metric set",
            description = "Deletes a metric definition. Rejected with METRIC_SET_METRIC_IN_USE when a dependent"
                    + " suite's overall score references it. An emptied set is kept. The set version is bumped and"
                    + " returned as ETag.")
    @ApiResponse(responseCode = "204", description = "Metric definition deleted")
    @ApiResponse(responseCode = "404", description = "Metric definition not found")
    @ApiResponse(responseCode = "409", description = "METRIC_SET_METRIC_IN_USE or VERSION_CONFLICT")
    public ResponseEntity<Void> delete(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Parameter(description = "Metric definition ID") @PathVariable UUID id,
            @Parameter(description = IF_MATCH_DESCRIPTION) @RequestHeader(value = "If-Match", required = false)
                    String ifMatch) {
        final long version = service.delete(metricSetId, id, versionHeaders.parseOptionalIfMatch(ifMatch));
        return ResponseEntity.noContent().eTag(versionHeaders.etag(version)).build();
    }
}
