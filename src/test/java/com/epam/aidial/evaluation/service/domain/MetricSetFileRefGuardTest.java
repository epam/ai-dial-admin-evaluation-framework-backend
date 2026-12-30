package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.properties.DialFileStorageProperties;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("MetricSetFileRefGuard")
class MetricSetFileRefGuardTest {

    private static final UUID SET_ID = UUID.randomUUID();
    private static final UUID OWNER_SUITE = UUID.randomUUID();
    private static final UUID OTHER_SUITE = UUID.randomUUID();
    private static final String PREFIX = "@ef/suites/";
    private static final String SCAN_PREFIX = "@ef/";

    @Mock
    private TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    @Mock
    private DialFileStorageProperties fileStorageProperties;

    private MetricSetFileRefGuard guard;

    @BeforeEach
    void setUp() {
        lenient().when(fileStorageProperties.getBucketAlias()).thenReturn("@ef");
        guard = new MetricSetFileRefGuard(metricDefinitionRepository, new FileRefValidator(fileStorageProperties));
    }

    @Test
    @DisplayName("A metric written into a PUBLIC set may not reference any suite's files")
    void assertShareable_suiteRef_refused() {
        final String bindings = constantBinding(PREFIX + OWNER_SUITE + "/doc.pdf");

        assertThatThrownBy(() -> guard.assertShareable("Faithfulness", "[]", bindings))
                .isInstanceOfSatisfying(MetricSetRuleException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET);
                    assertThat(ex.getMessage()).contains("'Faithfulness'");
                });
    }

    @Test
    @DisplayName("public/ references are shareable")
    void assertShareable_publicRef_passes() {
        assertThatCode(() -> guard.assertShareable("Faithfulness", constantBinding("public/shared/doc.pdf"), null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A dataset file reference is not shareable either: the dataset can be deleted under the set")
    void assertShareable_datasetRef_refused() {
        final String bindings = constantBinding("@ef/datasets/" + UUID.randomUUID() + "/doc.pdf");

        assertThatThrownBy(() -> guard.assertShareable("Faithfulness", bindings, null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET));
    }

    @Test
    @DisplayName("Publishing a set is refused naming every metric that references suite files")
    void assertSetShareable_namesOffendingMetrics() {
        when(metricDefinitionRepository.findBindingsContaining(SET_ID, SCAN_PREFIX))
                .thenReturn(List.of(
                        metric("A", constantBinding(PREFIX + OWNER_SUITE + "/a.pdf")),
                        metric("B", constantBinding(PREFIX + OTHER_SUITE + "/b.pdf"))));

        assertThatThrownBy(() -> guard.assertSetShareable(SET_ID))
                .isInstanceOf(MetricSetRuleException.class)
                .hasMessageContaining("'A', 'B'");
    }

    @Test
    @DisplayName("A set without suite file references can be published")
    void assertSetShareable_noRefs_passes() {
        when(metricDefinitionRepository.findBindingsContaining(SET_ID, SCAN_PREFIX))
                .thenReturn(List.of());

        assertThatCode(() -> guard.assertSetShareable(SET_ID)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Copying into a suite allows references to that suite's own files")
    void assertSetCopyableInto_ownFiles_pass() {
        when(metricDefinitionRepository.findBindingsContaining(SET_ID, SCAN_PREFIX))
                .thenReturn(List.of(metric("A", constantBinding(PREFIX + OWNER_SUITE + "/a.pdf"))));

        assertThatCode(() -> guard.assertSetCopyableInto(SET_ID, OWNER_SUITE)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Copying into a suite refuses dataset file references, even alongside the suite's own files")
    void assertSetCopyableInto_datasetFiles_refused() {
        when(metricDefinitionRepository.findBindingsContaining(SET_ID, SCAN_PREFIX))
                .thenReturn(List.of(metric(
                        "WithDatasetFile",
                        "[" + constantValue(PREFIX + OWNER_SUITE + "/a.pdf") + ","
                                + constantValue("@ef/datasets/" + UUID.randomUUID() + "/b.pdf") + "]")));

        assertThatThrownBy(() -> guard.assertSetCopyableInto(SET_ID, OWNER_SUITE))
                .isInstanceOf(MetricSetRuleException.class)
                .hasMessageContaining("'WithDatasetFile'");
    }

    @Test
    @DisplayName("Copying into a suite refuses references to another suite's files")
    void assertSetCopyableInto_otherSuiteFiles_refused() {
        when(metricDefinitionRepository.findBindingsContaining(SET_ID, SCAN_PREFIX))
                .thenReturn(List.of(metric(
                        "Mixed",
                        "[" + constantValue(PREFIX + OWNER_SUITE + "/a.pdf") + ","
                                + constantValue(PREFIX + OTHER_SUITE + "/b.pdf") + "]")));

        assertThatThrownBy(() -> guard.assertSetCopyableInto(SET_ID, OWNER_SUITE))
                .isInstanceOf(MetricSetRuleException.class)
                .hasMessageContaining("'Mixed'");
    }

    private static TestSuiteMetricDefinition metric(String name, String inputBindings) {
        return TestSuiteMetricDefinition.builder()
                .name(name)
                .configBindings("[]")
                .inputBindings(inputBindings)
                .build();
    }

    private static String constantBinding(String value) {
        return "[" + constantValue(value) + "]";
    }

    private static String constantValue(String value) {
        return "{\"property\":\"doc\",\"source\":{\"type\":\"Constant\",\"value\":\"" + value + "\"}}";
    }
}
