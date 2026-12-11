package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningCode;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningDto;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("MetricSetUsageChecker")
class MetricSetUsageCheckerTest {

    private static final UUID SET_ID = UUID.randomUUID();
    private static final UUID SUITE_ID = UUID.randomUUID();

    @Mock
    private MetricSetRepository metricSetRepository;

    @Mock
    private MetricSetSuiteProvider suiteProvider;

    @Mock
    private ScoreReferenceValidator scoreReferenceValidator;

    @InjectMocks
    private MetricSetUsageChecker checker;

    @Test
    @DisplayName("Removing a metric a dependent suite's score references is METRIC_SET_METRIC_IN_USE naming the suite")
    void referencedMetric_isInUse() {
        stubSuiteReferencing("Faithfulness");

        assertThatThrownBy(() -> checker.assertNotReferenced(SET_ID, Set.of("Faithfulness")))
                .isInstanceOfSatisfying(MetricSetRuleException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_SET_METRIC_IN_USE);
                    assertThat(ex.getMessage()).contains("Faithfulness").contains("Suite One");
                });
    }

    @Test
    @DisplayName("Removing a metric no dependent suite references passes")
    void unreferencedMetric_passes() {
        stubSuiteReferencing("Latency");

        assertThatCode(() -> checker.assertNotReferenced(SET_ID, Set.of("Faithfulness")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Only the unresolved-reference warnings count as references")
    void otherWarnings_areNotReferences() {
        TestSuite suite = TestSuite.builder().id(SUITE_ID).build();
        when(scoreReferenceValidator.validate(suite, Set.of()))
                .thenReturn(List.of(
                        ValidationWarningDto.builder()
                                .fieldName("overallScore")
                                .code(ValidationWarningCode.UNSUPPORTED_SCORE_FUNCTION)
                                .build(),
                        ValidationWarningDto.builder()
                                .fieldName("Faithfulness")
                                .code(ValidationWarningCode.UNRESOLVED_REFERENCE)
                                .build()));

        assertThat(checker.referencedNames(suite)).containsExactly("Faithfulness");
    }

    @Test
    @DisplayName("Nothing to check when no metric is being removed")
    void emptyNames_noLookups() {
        checker.assertNotReferenced(SET_ID, Set.of());

        verifyNoInteractions(metricSetRepository, suiteProvider, scoreReferenceValidator);
    }

    private void stubSuiteReferencing(String metricName) {
        TestSuite suite = TestSuite.builder().id(SUITE_ID).build();
        when(metricSetRepository.findDependents(SET_ID))
                .thenReturn(List.of(MetricSetDependent.builder()
                        .id(SUITE_ID)
                        .name("Suite One")
                        .build()));
        when(suiteProvider.getSuite(SUITE_ID)).thenReturn(suite);
        when(scoreReferenceValidator.validate(suite, Set.of()))
                .thenReturn(List.of(ValidationWarningDto.builder()
                        .fieldName(metricName)
                        .code(ValidationWarningCode.UNRESOLVED_REFERENCE)
                        .build()));
    }
}
