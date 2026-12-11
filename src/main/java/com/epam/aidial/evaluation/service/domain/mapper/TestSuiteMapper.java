package com.epam.aidial.evaluation.service.domain.mapper;

import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.ArgumentTemplateDto;
import com.epam.aidial.evaluation.runner.dto.EndpointContractDto;
import com.epam.aidial.evaluation.runner.dto.InputBindingDto;
import com.epam.aidial.evaluation.runner.dto.McpDeploymentReferenceDto;
import com.epam.aidial.evaluation.runner.dto.RequestDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.RequestTemplateDto;
import com.epam.aidial.evaluation.runner.dto.ResponseColumnDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteCloneRequestDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteResponseDto;
import com.epam.aidial.evaluation.runner.dto.ToolReferenceDto;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningDto;
import com.epam.aidial.evaluation.runner.model.MetricScoreAggregation;
import com.epam.aidial.evaluation.runner.model.SuiteType;
import com.epam.aidial.evaluation.runner.util.ValidationWarningsSerializer;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteRequestDto;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@LogExecution
@RequiredArgsConstructor
public class TestSuiteMapper {

    private final JsonbMapper jsonbMapper;
    private final ValidationWarningsSerializer warningsSerializer;

    /** Maps without suite attachments: {@code metricSetIds} is empty. Use the overload when the ids are known. */
    public TestSuiteResponseDto toDto(TestSuite entity) {
        return toDto(entity, List.of());
    }

    public TestSuiteResponseDto toDto(TestSuite entity, List<UUID> metricSetIds) {
        if (entity == null) {
            return null;
        }
        EndpointContractDto endpointRef = jsonbMapper.mapEndpointContract(entity.getEndpointRef());
        RequestTemplateDto requestTemplate = jsonbMapper.mapRequestTemplate(entity.getRequestTemplate());
        List<ResponseColumnDefinitionDto> responseColumns = jsonbMapper.mapResponseColumns(entity.getResponseColumns());
        List<InputBindingDto> inputBindings = jsonbMapper.mapInputBindings(entity.getInputBindings());
        McpDeploymentReferenceDto mcpDeploymentRef = jsonbMapper.mapMcpDeploymentRef(entity.getMcpDeploymentRef());
        ToolReferenceDto toolRef = jsonbMapper.mapToolRef(entity.getToolRef());
        ArgumentTemplateDto argumentTemplate = jsonbMapper.mapArgumentTemplate(entity.getArgumentTemplate());
        List<RequestDefinitionDto> additionalRequests =
                jsonbMapper.mapAdditionalRequests(entity.getAdditionalRequests());
        List<ValidationWarningDto> validationWarnings =
                warningsSerializer.deserializeWarnings(entity.getValidationWarnings());

        SuiteType suiteType = entity.getSuiteType();

        return TestSuiteResponseDto.builder()
                .id(entity.getId())
                .name(entity.getName())
                .description(entity.getDescription())
                .suiteType(suiteType)
                .datasetId(entity.getDatasetId())
                .metricSetIds(metricSetIds != null ? List.copyOf(metricSetIds) : List.of())
                .deploymentRef(jsonbMapper.map(entity.getDeploymentRef()))
                .routesRef(jsonbMapper.mapRouteRef(entity.getRoutesRef()))
                .endpointRef(endpointRef)
                .responseColumns(responseColumns)
                .requestTemplate(requestTemplate)
                .inputBindings(inputBindings)
                .mcpDeploymentRef(mcpDeploymentRef)
                .toolRef(toolRef)
                .argumentTemplate(argumentTemplate)
                .requestName(entity.getRequestName())
                .additionalRequests(additionalRequests)
                .valid(entity.isValid())
                .validationWarnings(validationWarnings)
                .version(entity.getVersion())
                .createdBy(entity.getCreatedBy())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .overallScore(jsonbMapper.mapOverallScore(entity.getOverallScore()))
                .testCaseOverallScore(jsonbMapper.mapTestCaseOverallScore(entity.getTestCaseOverallScore()))
                .overallScoreThreshold(entity.getOverallScoreThreshold())
                .metricScoreAggregation(MetricScoreAggregation.orDefault(entity.getMetricScoreAggregation()))
                .testCaseFilter(jsonbMapper.mapTestCaseFilter(entity.getTestCaseFilter()))
                .build();
    }

    public TestSuite toEntity(TestSuiteRequestDto dto, String createdBy) {
        if (dto == null) {
            return null;
        }
        SuiteType suiteType = dto.getSuiteType();
        return TestSuite.builder()
                .name(dto.getName())
                .description(dto.getDescription())
                .suiteType(suiteType)
                .datasetId(dto.getDatasetId())
                .deploymentRef(jsonbMapper.map(dto.getDeploymentRef()))
                .routesRef(jsonbMapper.mapRouteRef(dto.getRoutesRef()))
                .endpointRef(jsonbMapper.map(dto.getEndpointRef()))
                .responseColumns(jsonbMapper.mapResponseColumns(dto.getResponseColumns()))
                .requestTemplate(jsonbMapper.map(dto.getRequestTemplate()))
                .inputBindings(jsonbMapper.mapInputBindings(dto.getInputBindings()))
                .mcpDeploymentRef(jsonbMapper.mapMcpDeploymentRef(dto.getMcpDeploymentRef()))
                .toolRef(jsonbMapper.mapToolRef(dto.getToolRef()))
                .argumentTemplate(jsonbMapper.mapArgumentTemplate(dto.getArgumentTemplate()))
                .requestName(dto.getRequestName())
                .additionalRequests(jsonbMapper.mapAdditionalRequests(dto.getAdditionalRequests()))
                .overallScore(jsonbMapper.mapOverallScore(dto.getOverallScore()))
                .testCaseOverallScore(jsonbMapper.mapTestCaseOverallScore(dto.getTestCaseOverallScore()))
                .overallScoreThreshold(dto.getOverallScoreThreshold())
                .metricScoreAggregation(MetricScoreAggregation.orDefault(dto.getMetricScoreAggregation()))
                .testCaseFilter(jsonbMapper.mapTestCaseFilter(dto.getTestCaseFilter()))
                .valid(true)
                .validationWarnings("[]")
                .createdBy(createdBy)
                .build();
    }

    public void update(TestSuite entity, TestSuiteRequestDto dto) {
        if (entity == null || dto == null) {
            return;
        }
        entity.setName(dto.getName());
        entity.setDescription(dto.getDescription());
        entity.setSuiteType(dto.getSuiteType());
        entity.setDatasetId(dto.getDatasetId());
        entity.setDeploymentRef(jsonbMapper.map(dto.getDeploymentRef()));
        entity.setRoutesRef(jsonbMapper.mapRouteRef(dto.getRoutesRef()));
        entity.setEndpointRef(jsonbMapper.map(dto.getEndpointRef()));
        entity.setResponseColumns(jsonbMapper.mapResponseColumns(dto.getResponseColumns()));
        entity.setRequestTemplate(jsonbMapper.map(dto.getRequestTemplate()));
        entity.setInputBindings(jsonbMapper.mapInputBindings(dto.getInputBindings()));
        entity.setMcpDeploymentRef(jsonbMapper.mapMcpDeploymentRef(dto.getMcpDeploymentRef()));
        entity.setToolRef(jsonbMapper.mapToolRef(dto.getToolRef()));
        entity.setArgumentTemplate(jsonbMapper.mapArgumentTemplate(dto.getArgumentTemplate()));
        entity.setRequestName(dto.getRequestName());
        entity.setAdditionalRequests(jsonbMapper.mapAdditionalRequests(dto.getAdditionalRequests()));
        entity.setOverallScore(jsonbMapper.mapOverallScore(dto.getOverallScore()));
        entity.setTestCaseOverallScore(jsonbMapper.mapTestCaseOverallScore(dto.getTestCaseOverallScore()));
        entity.setOverallScoreThreshold(dto.getOverallScoreThreshold());
        if (dto.getMetricScoreAggregation() != null) {
            entity.setMetricScoreAggregation(dto.getMetricScoreAggregation());
        }
        entity.setTestCaseFilter(jsonbMapper.mapTestCaseFilter(dto.getTestCaseFilter()));
    }

    /**
     * Builds a new {@link TestSuite} entity for cloning, applying overrides from the request DTO.
     * Null fields in the DTO inherit from {@code source}. Suite-scoped DIAL file references in JSONB
     * fields ({@code inputBindings}, {@code requestTemplate}, {@code argumentTemplate},
     * {@code additionalRequests}) are rewritten from the source suite path to the new suite path so that
     * the cloned suite points to the files copied by {@code FileService.copyFilesBetweenSuites}. The
     * request chain ({@code additionalRequests}, {@code requestName}) has no clone-request override field
     * (see design R3) — it is always inherited from {@code source} verbatim, file-ref rewrite aside. The
     * clone inherits {@code datasetId} (unless overridden via {@code dto.datasetId}) from the source.
     * Test case rows are NOT cloned — they remain owned by the dataset; any file references inside
     * test-case data are left untouched by the suite-clone path.
     * isValid and validationWarnings are NOT set here — they are set by the synchronous validation step.
     */
    public TestSuite toCloneEntity(TestSuite source, TestSuiteCloneRequestDto dto, UUID newId, String createdBy) {
        String sourcePrefix = "@ef/suites/" + source.getId() + "/";
        String targetPrefix = "@ef/suites/" + newId + "/";

        SuiteType suiteType = source.getSuiteType();

        String deploymentRef =
                dto.getDeploymentRef() != null ? jsonbMapper.map(dto.getDeploymentRef()) : source.getDeploymentRef();
        String endpointRef =
                dto.getEndpointRef() != null ? jsonbMapper.map(dto.getEndpointRef()) : source.getEndpointRef();
        String responseColumns = dto.getResponseColumns() != null
                ? jsonbMapper.mapResponseColumns(dto.getResponseColumns())
                : source.getResponseColumns();
        String mcpDeploymentRef = dto.getMcpDeploymentRef() != null
                ? jsonbMapper.mapMcpDeploymentRef(dto.getMcpDeploymentRef())
                : source.getMcpDeploymentRef();
        String toolRef = dto.getToolRef() != null ? jsonbMapper.mapToolRef(dto.getToolRef()) : source.getToolRef();

        String inputBindings = dto.getInputBindings() != null
                ? jsonbMapper.mapInputBindings(dto.getInputBindings())
                : source.getInputBindings();
        if (inputBindings != null) {
            inputBindings = inputBindings.replace(sourcePrefix, targetPrefix);
        }

        String requestTemplate = dto.getRequestTemplate() != null
                ? jsonbMapper.map(dto.getRequestTemplate())
                : source.getRequestTemplate();
        if (requestTemplate != null) {
            requestTemplate = requestTemplate.replace(sourcePrefix, targetPrefix);
        }

        String argumentTemplate = dto.getArgumentTemplate() != null
                ? jsonbMapper.mapArgumentTemplate(dto.getArgumentTemplate())
                : source.getArgumentTemplate();
        if (argumentTemplate != null) {
            argumentTemplate = argumentTemplate.replace(sourcePrefix, targetPrefix);
        }

        // No clone-request override for the chain (see design R3) — always inherited from source, with
        // suite-scoped file refs inside the additional_requests blob rewritten like the other JSONB fields.
        String additionalRequests = source.getAdditionalRequests();
        if (additionalRequests != null) {
            additionalRequests = additionalRequests.replace(sourcePrefix, targetPrefix);
        }

        UUID datasetId = dto.getDatasetId() != null ? dto.getDatasetId() : source.getDatasetId();

        return TestSuite.builder()
                .id(newId)
                .name(dto.getName())
                .description(dto.getDescription() != null ? dto.getDescription() : source.getDescription())
                .suiteType(suiteType)
                .datasetId(datasetId)
                .deploymentRef(deploymentRef)
                .routesRef(source.getRoutesRef())
                .endpointRef(endpointRef)
                .responseColumns(responseColumns)
                .requestTemplate(requestTemplate)
                .inputBindings(inputBindings)
                .mcpDeploymentRef(mcpDeploymentRef)
                .toolRef(toolRef)
                .argumentTemplate(argumentTemplate)
                .requestName(source.getRequestName())
                .additionalRequests(additionalRequests)
                .overallScore(source.getOverallScore())
                .testCaseOverallScore(source.getTestCaseOverallScore())
                .overallScoreThreshold(source.getOverallScoreThreshold())
                .metricScoreAggregation(source.getMetricScoreAggregation())
                .testCaseFilter(source.getTestCaseFilter())
                .version(0L)
                .createdBy(createdBy)
                .build();
    }

    /**
     * Converts a {@link TestSuite} entity back to a {@link TestSuiteRequestDto} for use in validation.
     * Reverse-maps all JSONB-backed fields through {@link JsonbMapper}, mirroring {@link #toDto(TestSuite)}.
     */
    public TestSuiteRequestDto toRequestDto(TestSuite entity) {
        if (entity == null) {
            return null;
        }
        SuiteType suiteType = entity.getSuiteType();
        return TestSuiteRequestDto.builder()
                .name(entity.getName())
                .description(entity.getDescription())
                .suiteType(suiteType)
                .datasetId(entity.getDatasetId())
                .deploymentRef(jsonbMapper.map(entity.getDeploymentRef()))
                .routesRef(jsonbMapper.mapRouteRef(entity.getRoutesRef()))
                .endpointRef(jsonbMapper.mapEndpointContract(entity.getEndpointRef()))
                .responseColumns(
                        entity.getResponseColumns() != null
                                ? jsonbMapper.mapResponseColumns(entity.getResponseColumns())
                                : null)
                .requestTemplate(jsonbMapper.mapRequestTemplate(entity.getRequestTemplate()))
                .inputBindings(
                        entity.getInputBindings() != null
                                ? jsonbMapper.mapInputBindings(entity.getInputBindings())
                                : null)
                .mcpDeploymentRef(jsonbMapper.mapMcpDeploymentRef(entity.getMcpDeploymentRef()))
                .toolRef(jsonbMapper.mapToolRef(entity.getToolRef()))
                .argumentTemplate(jsonbMapper.mapArgumentTemplate(entity.getArgumentTemplate()))
                .requestName(entity.getRequestName())
                .additionalRequests(
                        entity.getAdditionalRequests() != null
                                ? jsonbMapper.mapAdditionalRequests(entity.getAdditionalRequests())
                                : null)
                .overallScore(jsonbMapper.mapOverallScore(entity.getOverallScore()))
                .testCaseOverallScore(jsonbMapper.mapTestCaseOverallScore(entity.getTestCaseOverallScore()))
                .overallScoreThreshold(entity.getOverallScoreThreshold())
                .metricScoreAggregation(MetricScoreAggregation.orDefault(entity.getMetricScoreAggregation()))
                .testCaseFilter(jsonbMapper.mapTestCaseFilter(entity.getTestCaseFilter()))
                .build();
    }
}
