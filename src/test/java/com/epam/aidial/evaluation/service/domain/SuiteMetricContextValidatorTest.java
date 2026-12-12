package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.Dataset;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.service.domain.SuiteMetricContextValidator.SuiteMetricContext;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.mapper.JsonbMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("SuiteMetricContextValidator")
class SuiteMetricContextValidatorTest {

    private static final UUID DATASET_ID = UUID.randomUUID();

    @Mock
    private DatasetQueryService datasetQueryService;

    @Mock
    private ResponseColumnUnionResolver responseColumnUnionResolver;

    @Mock
    private MetricDefinitionValidationService metricDefinitionValidationService;

    @Mock
    private JsonbMapper jsonbMapper;

    @InjectMocks
    private SuiteMetricContextValidator validator;

    @Test
    @DisplayName("The context is the bound dataset's schema and the suite's response-column union")
    void contextOf_usesDatasetSchemaAndColumnUnion() {
        TestSuite suite =
                TestSuite.builder().id(UUID.randomUUID()).datasetId(DATASET_ID).build();
        when(datasetQueryService.findById(DATASET_ID))
                .thenReturn(Optional.of(Dataset.builder()
                        .id(DATASET_ID)
                        .testCaseSchema("[{\"name\":\"q\"}]")
                        .build()));
        when(responseColumnUnionResolver.unionJson(suite)).thenReturn("[{\"name\":\"answer\"}]");

        SuiteMetricContext context = validator.contextOf(suite);

        assertThat(context.testCaseSchemaJson()).isEqualTo("[{\"name\":\"q\"}]");
        assertThat(context.responseColumnsJson()).isEqualTo("[{\"name\":\"answer\"}]");
    }

    @Test
    @DisplayName("An unbound suite has no test case schema, so test case references cannot resolve")
    void contextOf_unboundSuite_hasNoSchema() {
        TestSuite suite = TestSuite.builder().id(UUID.randomUUID()).build();
        when(responseColumnUnionResolver.unionJson(suite)).thenReturn("[]");

        assertThat(validator.contextOf(suite).testCaseSchemaJson()).isNull();
    }

    @Test
    @DisplayName("The same metric can be valid for one suite and unresolved for another")
    void sameMetric_differentSuites_differentVerdicts() {
        AggregatedMetricDefinition metric = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .configBindings("[]")
                .inputBindings("[]")
                .versionConfigSchema("{}")
                .versionInputSchema("{}")
                .versionOutputSchema("{}")
                .build();
        SuiteMetricContext declaresAnswer = new SuiteMetricContext("[]", "[{\"name\":\"answer\"}]");
        SuiteMetricContext withoutAnswer = new SuiteMetricContext("[]", "[]");
        when(jsonbMapper.mapMetricBindings("[]")).thenReturn(List.of());
        when(metricDefinitionValidationService.validate(
                        any(), any(), any(), any(), any(), eq("[{\"name\":\"answer\"}]"), any()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());
        when(metricDefinitionValidationService.validate(any(), any(), any(), any(), any(), eq("[]"), any()))
                .thenReturn(ValidationResult.builder()
                        .valid(false)
                        .warnings(List.of())
                        .build());

        assertThat(validator.validate(metric, declaresAnswer).isValid()).isTrue();
        assertThat(validator.validate(metric, withoutAnswer).isValid()).isFalse();
    }

    @Test
    @DisplayName("validateAll returns one verdict per metric id")
    void validateAll_keysVerdictsByMetricId() {
        TestSuite suite = TestSuite.builder().id(UUID.randomUUID()).build();
        AggregatedMetricDefinition first =
                AggregatedMetricDefinition.builder().id(UUID.randomUUID()).build();
        AggregatedMetricDefinition second =
                AggregatedMetricDefinition.builder().id(UUID.randomUUID()).build();
        when(responseColumnUnionResolver.unionJson(suite)).thenReturn("[]");
        when(metricDefinitionValidationService.validate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());

        Map<UUID, ValidationResult> results = validator.validateAll(suite, List.of(first, second));

        assertThat(results).containsOnlyKeys(first.getId(), second.getId());
    }

    @Test
    @DisplayName("Metrics sharing a name, ignoring case, across the suite's sets are all flagged invalid")
    void validateAll_duplicateNames_flaggedInvalid() {
        TestSuite suite = TestSuite.builder().id(UUID.randomUUID()).build();
        AggregatedMetricDefinition first = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .name("Faithfulness")
                .build();
        AggregatedMetricDefinition second = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .name("faithfulness")
                .build();
        AggregatedMetricDefinition other = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .name("Latency")
                .build();
        when(responseColumnUnionResolver.unionJson(suite)).thenReturn("[]");
        when(metricDefinitionValidationService.validate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());

        Map<UUID, ValidationResult> results = validator.validateAll(suite, List.of(first, second, other));

        assertThat(results.get(first.getId()).isValid()).isFalse();
        assertThat(results.get(second.getId()).isValid()).isFalse();
        assertThat(results.get(first.getId()).getWarnings())
                .singleElement()
                .satisfies(w -> assertThat(w.getMessage()).contains("Faithfulness"));
        assertThat(results.get(other.getId()).isValid()).isTrue();
    }

    @Test
    @DisplayName("Unreadable stored bindings are treated as no bindings instead of failing the read")
    void unreadableBindings_treatedAsEmpty() {
        AggregatedMetricDefinition metric = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .configBindings("not-json")
                .inputBindings("")
                .build();
        when(jsonbMapper.mapMetricBindings("not-json")).thenThrow(new IllegalArgumentException("bad"));
        when(metricDefinitionValidationService.validate(
                        eq(List.of()), eq(List.of()), any(), any(), any(), any(), any()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());

        assertThat(validator
                        .validate(metric, new SuiteMetricContext(null, "[]"))
                        .isValid())
                .isTrue();
    }
}
