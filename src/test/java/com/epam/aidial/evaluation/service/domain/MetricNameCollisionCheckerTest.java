package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("MetricNameCollisionChecker")
class MetricNameCollisionCheckerTest {

    private static final UUID SET_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID SET_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID SET_C = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID SUITE_1 = UUID.randomUUID();

    @Mock
    private MetricSetRepository metricSetRepository;

    @Mock
    private TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    @InjectMocks
    private MetricNameCollisionChecker checker;

    @Test
    @DisplayName("Attaching sets that share a metric name, ignoring case, is a METRIC_NAME_COLLISION")
    void attach_sameNameIgnoringCase_collides() {
        when(metricDefinitionRepository.findNamesGroupedByMetricSetIds(List.of(SET_A, SET_B)))
                .thenReturn(Map.of(SET_A, Set.of("Faithfulness"), SET_B, Set.of("faithfulness", "Latency")));

        assertThatThrownBy(() -> checker.assertNoCollisionAcross(SUITE_1, List.of(SET_A, SET_B)))
                .isInstanceOfSatisfying(MetricSetRuleException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION);
                    assertThat(ex.getMessage()).contains("'faithfulness'");
                });
    }

    @Test
    @DisplayName("Attaching sets with disjoint metric names passes")
    void attach_disjointNames_passes() {
        when(metricDefinitionRepository.findNamesGroupedByMetricSetIds(any()))
                .thenReturn(Map.of(SET_A, Set.of("Faithfulness"), SET_B, Set.of("Latency")));

        assertThatCode(() -> checker.assertNoCollisionAcross(SUITE_1, List.of(SET_A, SET_B)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A write whose name exists in a sibling set of a dependent suite names that suite")
    void write_nameInSiblingSet_collidesNamingSuite() {
        when(metricSetRepository.findDependents(SET_A))
                .thenReturn(List.of(MetricSetDependent.builder()
                        .id(SUITE_1)
                        .name("Suite One")
                        .build()));
        when(metricSetRepository.findAttachedSets(SUITE_1)).thenReturn(List.of(set(SET_A), set(SET_B)));
        when(metricDefinitionRepository.findNamesByMetricSetIds(Set.of(SET_B))).thenReturn(Set.of("Latency"));

        assertThatThrownBy(() -> checker.assertNameFreeForWrite(SET_A, "LATENCY"))
                .isInstanceOfSatisfying(MetricSetRuleException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION);
                    assertThat(ex.getMessage()).contains("LATENCY").contains("Suite One");
                });
    }

    @Test
    @DisplayName("A write into a set attached to no suite never collides")
    void write_noDependents_passes() {
        when(metricSetRepository.findDependents(SET_A)).thenReturn(List.of());

        assertThatCode(() -> checker.assertNameFreeForWrite(SET_A, "Anything")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Copying names into a suite collides with its attached sets, except the ignored set")
    void copy_collidesUnlessSetIgnored() {
        when(metricSetRepository.findAttachedSets(SUITE_1)).thenReturn(List.of(set(SET_A), set(SET_B)));
        when(metricDefinitionRepository.findNamesByMetricSetIds(Set.of(SET_A, SET_B)))
                .thenReturn(Set.of("Faithfulness"));
        when(metricDefinitionRepository.findNamesByMetricSetIds(Set.of(SET_B))).thenReturn(Set.of());

        assertThatThrownBy(() -> checker.assertNamesFreeInSuite(SUITE_1, List.of("faithfulness"), Set.of()))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION));
        assertThatCode(() -> checker.assertNamesFreeInSuite(SUITE_1, List.of("faithfulness"), Set.of(SET_A)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("All affected sets (the set and its suites' other sets) are locked in a single ordered call")
    void lockAffected_locksOwnAndSiblingSetsTogether() {
        when(metricSetRepository.findDependents(SET_A))
                .thenReturn(List.of(
                        MetricSetDependent.builder().id(SUITE_1).name("S").build()));
        when(metricSetRepository.findAttachedSets(SUITE_1)).thenReturn(List.of(set(SET_C), set(SET_A), set(SET_B)));

        checker.lockAffectedSets(SET_A);

        ArgumentCaptor<Collection<UUID>> captor = ArgumentCaptor.captor();
        verify(metricSetRepository).findAllByIdsForUpdate(captor.capture());
        assertThat(captor.getValue()).containsExactlyInAnyOrder(SET_A, SET_B, SET_C);
    }

    @Test
    @DisplayName("When a suite attaches the set while locking, the lock is widened to the new affected sets")
    void lockAffected_widensWhenDependentsChangeDuringLock() {
        MetricSetDependent suite =
                MetricSetDependent.builder().id(SUITE_1).name("S").build();
        when(metricSetRepository.findDependents(SET_A)).thenReturn(List.of()).thenReturn(List.of(suite));
        when(metricSetRepository.findAttachedSets(SUITE_1)).thenReturn(List.of(set(SET_A), set(SET_B)));

        checker.lockAffectedSets(SET_A);

        ArgumentCaptor<Collection<UUID>> captor = ArgumentCaptor.captor();
        verify(metricSetRepository, times(2)).findAllByIdsForUpdate(captor.capture());
        assertThat(captor.getAllValues().get(0)).containsExactlyInAnyOrder(SET_A);
        assertThat(captor.getAllValues().get(1)).containsExactlyInAnyOrder(SET_A, SET_B);
    }

    private static MetricSet set(UUID id) {
        return MetricSet.builder().id(id).build();
    }
}
