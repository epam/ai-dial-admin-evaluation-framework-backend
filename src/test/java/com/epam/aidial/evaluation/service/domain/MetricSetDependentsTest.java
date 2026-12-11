package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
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
    @DisplayName("Dependent suites are locked in the order the repository lists them (ascending id)")
    void lockSuites_locksInListedOrder() {
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(suite(SUITE_A), suite(SUITE_B)));

        List<MetricSetDependent> locked = dependents.lockSuites(SET_ID);

        InOrder order = Mockito.inOrder(suiteProvider);
        order.verify(suiteProvider).lockSuite(SUITE_A);
        order.verify(suiteProvider).lockSuite(SUITE_B);
        assertThat(locked).extracting(MetricSetDependent::getId).containsExactly(SUITE_A, SUITE_B);
    }

    @Test
    @DisplayName("Every dependent suite gets its score warnings refreshed")
    void refresh_refreshesEverySuite() {
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(suite(SUITE_A), suite(SUITE_B)));

        dependents.refreshScoreWarnings(SET_ID);

        verify(suiteProvider).refreshScoreWarnings(SUITE_A);
        verify(suiteProvider).refreshScoreWarnings(SUITE_B);
    }

    @Test
    @DisplayName("One suite failing to refresh is isolated: the others are still refreshed and nothing is thrown")
    void refresh_oneFailureDoesNotStopOthers() {
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(suite(SUITE_A), suite(SUITE_B)));
        doThrow(new IllegalStateException("boom")).when(suiteProvider).refreshScoreWarnings(eq(SUITE_A));

        dependents.refreshScoreWarnings(SET_ID);

        verify(suiteProvider).refreshScoreWarnings(SUITE_B);
        verify(suiteProvider, Mockito.times(2)).refreshScoreWarnings(any());
    }

    private static MetricSetDependent suite(UUID id) {
        return MetricSetDependent.builder().id(id).name("S-" + id).build();
    }
}
