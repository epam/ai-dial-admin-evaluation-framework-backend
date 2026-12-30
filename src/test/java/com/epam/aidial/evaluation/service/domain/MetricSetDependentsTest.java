package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("MetricSetDependents")
class MetricSetDependentsTest {

    private static final UUID SET_ID = UUID.randomUUID();
    private static final UUID SUITE_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID SUITE_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @Mock
    private MetricSetRepository metricSetRepository;

    @Mock
    private MetricSetSuiteProvider suiteProvider;

    @InjectMocks
    private MetricSetDependents dependents;

    @Test
    @DisplayName("Every dependent suite gets its score warnings refreshed")
    void refresh_refreshesEverySuite() {
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(suite(SUITE_A), suite(SUITE_B)));

        dependents.refreshScoreWarnings(SET_ID);

        verify(suiteProvider).refreshScoreWarnings(SUITE_A);
        verify(suiteProvider).refreshScoreWarnings(SUITE_B);
    }

    @Test
    @DisplayName("A suite failing to refresh fails the whole edit: a failed write aborts the transaction anyway")
    void refresh_failurePropagates() {
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(suite(SUITE_A), suite(SUITE_B)));
        doThrow(new IllegalStateException("boom")).when(suiteProvider).refreshScoreWarnings(eq(SUITE_A));

        assertThatThrownBy(() -> dependents.refreshScoreWarnings(SET_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");

        verify(suiteProvider, never()).refreshScoreWarnings(SUITE_B);
    }

    private static MetricSetDependent suite(UUID id) {
        return MetricSetDependent.builder().id(id).name("S-" + id).build();
    }
}
