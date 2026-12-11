package com.epam.aidial.evaluation.web.controller;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.service.domain.MetricSetMetricDefinitionService;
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
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@LogExecution
@Validated
@RequestMapping("/api/v1/metric-sets/{metricSetId}/metric-definitions")
@RequiredArgsConstructor
@Tag(name = "Metric Set Metric Definitions", description = "Manage the metric definitions inside a metric set")
public class MetricSetMetricDefinitionController {

    private final MetricSetMetricDefinitionService service;
    private final PaginationParamResolver paginationParamResolver;

    @PostMapping
    @Operation(
            summary = "Create a metric definition in a metric set",
            description = "Adds a metric definition to the set. The client must supply metricDeclarationVersionId"
                    + " explicitly. For a PUBLIC set, every suite it is attached to is revalidated.")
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
            description = "Duplicate name in the set (UNIQUE_CONSTRAINT_VIOLATION), or a name collision with another"
                    + " set attached to a dependent suite (METRIC_NAME_COLLISION)")
    @ResponseStatus(HttpStatus.CREATED)
    public TestSuiteMetricDefinitionResponseDto create(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Valid @RequestBody TestSuiteMetricDefinitionRequestDto dto) {
        return service.create(metricSetId, dto);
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
                    + " overall score references is rejected with METRIC_SET_METRIC_IN_USE.")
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
            description = "Duplicate name, METRIC_NAME_COLLISION, or METRIC_SET_METRIC_IN_USE")
    public TestSuiteMetricDefinitionResponseDto update(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Parameter(description = "Metric definition ID") @PathVariable UUID id,
            @Valid @RequestBody TestSuiteMetricDefinitionRequestDto dto) {
        return service.update(metricSetId, id, dto);
    }

    @DeleteMapping("/{id}")
    @Operation(
            summary = "Delete a metric definition from a metric set",
            description = "Deletes a metric definition. Rejected with METRIC_SET_METRIC_IN_USE when a dependent"
                    + " suite's overall score references it. An emptied set is kept.")
    @ApiResponse(responseCode = "204", description = "Metric definition deleted")
    @ApiResponse(responseCode = "404", description = "Metric definition not found")
    @ApiResponse(responseCode = "409", description = "METRIC_SET_METRIC_IN_USE")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "Metric set ID") @PathVariable UUID metricSetId,
            @Parameter(description = "Metric definition ID") @PathVariable UUID id) {
        service.delete(metricSetId, id);
    }
}
