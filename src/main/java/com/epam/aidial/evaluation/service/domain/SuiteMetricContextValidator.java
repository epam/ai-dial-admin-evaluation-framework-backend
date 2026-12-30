package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.Dataset;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningCode;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricParameterBindingDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.mapper.JsonbMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
 *
 * <p>When the metrics passed to {@link #validateAll} are a suite's full union, a metric name that occurs more than
 * once (ignoring case) is flagged invalid: the cross-set name rule is only checked best-effort on write, so a
 * concurrent write can leave such a state, and this makes it visible.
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

    /**
     * The suite-independent part only (declaration/version schemas, binding shape; no column checks), recomputed from
     * the metric's current state. This is what a set-scoped read reports: the stored {@code is_valid} of rows migrated
     * from before metric sets still carries an old suite-context verdict.
     */
    public ValidationResult validateSuiteIndependent(AggregatedMetricDefinition tsmd) {
        return metricDefinitionValidationService.validateWithoutSuiteContext(
                parseBindings(tsmd.getConfigBindings(), tsmd.getId()),
                parseBindings(tsmd.getInputBindings(), tsmd.getId()),
                tsmd.getVersionConfigSchema(),
                tsmd.getVersionInputSchema(),
                tsmd.getVersionOutputSchema());
    }

    /**
     * Validation result per metric id for the given metrics (the suite's full union) in the suite's context,
     * including the duplicate-name flag.
     */
    public Map<UUID, ValidationResult> validateAll(TestSuite suite, List<AggregatedMetricDefinition> tsmds) {
        final SuiteMetricContext context = contextOf(suite);
        final Set<String> duplicateNames = duplicateNamesOf(tsmds);
        final Map<UUID, ValidationResult> results = new HashMap<>();
        for (AggregatedMetricDefinition tsmd : tsmds) {
            final ValidationResult result = validate(tsmd, context);
            results.put(
                    tsmd.getId(),
                    tsmd.getName() != null && duplicateNames.contains(lower(tsmd.getName()))
                            ? withDuplicateNameWarning(result, tsmd)
                            : result);
        }
        return results;
    }

    private static Set<String> duplicateNamesOf(List<AggregatedMetricDefinition> tsmds) {
        final Set<String> seen = new HashSet<>();
        final Set<String> duplicates = new HashSet<>();
        for (AggregatedMetricDefinition tsmd : tsmds) {
            if (tsmd.getName() != null && !seen.add(lower(tsmd.getName()))) {
                duplicates.add(lower(tsmd.getName()));
            }
        }
        return duplicates;
    }

    private static ValidationResult withDuplicateNameWarning(ValidationResult result, AggregatedMetricDefinition tsmd) {
        final List<ValidationWarningDto> warnings =
                new ArrayList<>(result.getWarnings() == null ? List.of() : result.getWarnings());
        warnings.add(ValidationWarningDto.builder()
                .fieldName("name")
                .path("$.name")
                .code(ValidationWarningCode.INVALID_INPUT)
                .message("Metric name '" + tsmd.getName()
                        + "' exists in more than one metric set attached to this test suite; rename one of them")
                .build());
        return ValidationResult.builder().valid(false).warnings(warnings).build();
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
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
