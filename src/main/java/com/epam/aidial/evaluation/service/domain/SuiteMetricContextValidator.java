package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.Dataset;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.dto.MetricParameterBindingDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.mapper.JsonbMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Validates metric definitions in the context of one suite: bindings against the suite's dataset schema and the
 * suite's response-column union. A shared metric can be valid for one suite and invalid for another, so the stored
 * {@code is_valid} of a definition is only its suite-independent result and this is what says whether a metric is
 * usable for a given suite. The result is a superset of the stored one (the same schema checks plus the two column
 * reference checks). Suite validity itself stays configuration-only and is not affected.
 */
@Slf4j
@Component
@LogExecution
@RequiredArgsConstructor
public class SuiteMetricContextValidator {

    private final DatasetQueryService datasetQueryService;
    private final ResponseColumnUnionResolver responseColumnUnionResolver;
    private final MetricDefinitionValidationService metricDefinitionValidationService;
    private final JsonbMapper jsonbMapper;

    /** The suite-side inputs of the validation: the dataset's test case schema and the response-column union. */
    public record SuiteMetricContext(String testCaseSchemaJson, String responseColumnsJson) {}

    /** Resolves the context once so it can be applied to every metric of the suite. */
    public SuiteMetricContext contextOf(TestSuite suite) {
        final String schemaJson = suite.getDatasetId() == null
                ? null
                : datasetQueryService
                        .findById(suite.getDatasetId())
                        .map(Dataset::getTestCaseSchema)
                        .orElse(null);
        return new SuiteMetricContext(schemaJson, responseColumnUnionResolver.unionJson(suite));
    }

    public ValidationResult validate(AggregatedMetricDefinition tsmd, SuiteMetricContext context) {
        return metricDefinitionValidationService.validate(
                parseBindings(tsmd.getConfigBindings(), tsmd.getId()),
                parseBindings(tsmd.getInputBindings(), tsmd.getId()),
                tsmd.getVersionConfigSchema(),
                tsmd.getVersionInputSchema(),
                context.testCaseSchemaJson(),
                context.responseColumnsJson(),
                tsmd.getVersionOutputSchema());
    }

    /** Validation result per metric id for the given metrics in the suite's context. */
    public Map<UUID, ValidationResult> validateAll(TestSuite suite, List<AggregatedMetricDefinition> tsmds) {
        final SuiteMetricContext context = contextOf(suite);
        final Map<UUID, ValidationResult> results = new HashMap<>();
        for (AggregatedMetricDefinition tsmd : tsmds) {
            results.put(tsmd.getId(), validate(tsmd, context));
        }
        return results;
    }

    private List<MetricParameterBindingDto> parseBindings(String bindingsJson, UUID tsmdId) {
        if (bindingsJson == null || bindingsJson.isBlank()) {
            return List.of();
        }
        try {
            return jsonbMapper.mapMetricBindings(bindingsJson);
        } catch (IllegalArgumentException e) {
            log.warn("Failed to parse bindings for metric definition {}: {}", tsmdId, e.getMessage(), e);
            return List.of();
        }
    }
}
