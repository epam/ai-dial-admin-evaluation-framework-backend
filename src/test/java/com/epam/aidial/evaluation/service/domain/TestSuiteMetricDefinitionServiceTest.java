package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningCode;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningDto;
import com.epam.aidial.evaluation.service.domain.SuiteMetricContextValidator.SuiteMetricContext;
import com.epam.aidial.evaluation.service.domain.dto.AggregatedMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricDefinitionWriteResult;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMetricDefinitionMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("TestSuiteMetricDefinitionService (suite alias over Metric Sets)")
class TestSuiteMetricDefinitionServiceTest {

    private static final UUID SUITE_ID = UUID.randomUUID();
    private static final UUID SET_ID = UUID.randomUUID();

    @Mock
    private TestSuiteMetricDefinitionRepository repository;

    @Mock
    private MetricSetService metricSetService;

    @Mock
    private MetricSetMetricDefinitionService setMetricDefinitionService;

    @Mock
    private MetricSetSuiteProvider suiteProvider;

    @Mock
    private SuiteMetricContextValidator contextValidator;

    @Mock
    private MetricNameCollisionChecker collisionChecker;

    @Mock
    private TestSuiteMetricDefinitionMapper mapper;

    @Mock
    private SortParser sortParser;

    @Mock
    private FilterParser filterParser;

    @InjectMocks
    private TestSuiteMetricDefinitionService service;

    @Test
    @DisplayName("Create appends to the suite's private set and returns the metric in context")
    void create_appendsToPrivateSet() {
        final UUID metricId = UUID.randomUUID();
        TestSuiteMetricDefinitionRequestDto request = new TestSuiteMetricDefinitionRequestDto();
        when(metricSetService.findOrCreatePrivateSet(SUITE_ID, null)).thenReturn(set(SET_ID));
        when(setMetricDefinitionService.create(SET_ID, request, null))
                .thenReturn(new MetricDefinitionWriteResult(
                        TestSuiteMetricDefinitionResponseDto.builder()
                                .id(metricId)
                                .build(),
                        1L));
        stubReadInContext(metricId, true);

        TestSuiteMetricDefinitionResponseDto result = service.create(SUITE_ID, request, null);

        var order = inOrder(metricSetService, setMetricDefinitionService);
        order.verify(metricSetService).findOrCreatePrivateSet(SUITE_ID, null);
        order.verify(setMetricDefinitionService).create(SET_ID, request, null);
        assertThat(result.getId()).isEqualTo(metricId);
    }

    @Test
    @DisplayName("A name collision aborts the create after the set step, so the surrounding transaction rolls it back")
    void create_collision_propagatesAndReturnsNothing() {
        TestSuiteMetricDefinitionRequestDto request = new TestSuiteMetricDefinitionRequestDto();
        when(metricSetService.findOrCreatePrivateSet(SUITE_ID, null)).thenReturn(set(SET_ID));
        doThrow(new MetricSetRuleException(MetricSetErrorCode.METRIC_NAME_COLLISION, "collision"))
                .when(setMetricDefinitionService)
                .create(SET_ID, request, null);

        assertThatThrownBy(() -> service.create(SUITE_ID, request, null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION));

        verify(repository, never()).findByIdAndTestSuiteId(any(), any());
    }

    @Test
    @DisplayName("Create on an unknown suite is a 404 and creates no set")
    void create_unknownSuite_notFound() {
        when(suiteProvider.getSuite(SUITE_ID)).thenThrow(new EntityNotFoundException("no suite"));

        assertThatThrownBy(() -> service.create(SUITE_ID, new TestSuiteMetricDefinitionRequestDto(), null))
                .isInstanceOf(EntityNotFoundException.class);

        verify(metricSetService, never()).findOrCreatePrivateSet(any(), any());
    }

    @Test
    @DisplayName("Update delegates to the owning set, whether private or an attached PUBLIC one")
    void update_delegatesToOwningSet() {
        final UUID publicSetId = UUID.randomUUID();
        final UUID metricId = UUID.randomUUID();
        TestSuiteMetricDefinitionRequestDto request = new TestSuiteMetricDefinitionRequestDto();
        TestSuiteMetricDefinition existing = TestSuiteMetricDefinition.builder()
                .id(metricId)
                .metricSetId(publicSetId)
                .build();
        stubReadInContext(existing, true);

        service.update(SUITE_ID, metricId, request);

        // The legacy endpoint has no If-Match: the set edit is unconditional.
        verify(setMetricDefinitionService).update(publicSetId, metricId, request, null);
    }

    @Test
    @DisplayName("A metric outside the suite's union is a 404 for update and delete")
    void updateAndDelete_metricNotInUnion_notFound() {
        final UUID metricId = UUID.randomUUID();
        when(repository.findByIdAndTestSuiteId(metricId, SUITE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(SUITE_ID, metricId, new TestSuiteMetricDefinitionRequestDto()))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> service.delete(SUITE_ID, metricId)).isInstanceOf(EntityNotFoundException.class);

        verify(setMetricDefinitionService, never()).delete(any(), any(), any());
    }

    @Test
    @DisplayName("Delete removes the metric from its set, then drops the set when it is a now-empty private set")
    void delete_removesMetricThenDropsEmptyPrivateSet() {
        final UUID metricId = UUID.randomUUID();
        when(repository.findByIdAndTestSuiteId(metricId, SUITE_ID))
                .thenReturn(Optional.of(TestSuiteMetricDefinition.builder()
                        .id(metricId)
                        .metricSetId(SET_ID)
                        .build()));

        service.delete(SUITE_ID, metricId);

        var order = inOrder(setMetricDefinitionService, metricSetService);
        order.verify(setMetricDefinitionService).delete(SET_ID, metricId, null);
        order.verify(metricSetService).deletePrivateSetIfEmpty(SET_ID);
    }

    @Test
    @DisplayName("Reads report the metric's validity in this suite's context, not the stored one")
    void getById_reportsSuiteContextValidity() {
        final UUID metricId = UUID.randomUUID();
        TestSuiteMetricDefinitionResponseDto stored = TestSuiteMetricDefinitionResponseDto.builder()
                .id(metricId)
                .valid(true)
                .validationWarnings(List.of())
                .build();
        TestSuiteMetricDefinition entity =
                TestSuiteMetricDefinition.builder().id(metricId).build();
        when(repository.findByIdAndTestSuiteId(metricId, SUITE_ID)).thenReturn(Optional.of(entity));
        when(mapper.toDto(entity, SUITE_ID)).thenReturn(stored);
        AggregatedMetricDefinition aggregated =
                AggregatedMetricDefinition.builder().id(metricId).build();
        when(repository.findAllAggregatedByTestSuiteId(SUITE_ID)).thenReturn(List.of(aggregated));
        TestSuite suite = TestSuite.builder().id(SUITE_ID).build();
        when(suiteProvider.getSuite(SUITE_ID)).thenReturn(suite);
        ValidationWarningDto warning = ValidationWarningDto.builder()
                .fieldName("answer")
                .code(ValidationWarningCode.UNRESOLVED_REFERENCE)
                .build();
        when(contextValidator.validateAll(suite, List.of(aggregated)))
                .thenReturn(Map.of(
                        metricId,
                        ValidationResult.builder()
                                .valid(false)
                                .warnings(List.of(warning))
                                .build()));

        TestSuiteMetricDefinitionResponseDto result = service.getById(SUITE_ID, metricId);

        assertThat(result.isValid()).isFalse();
        assertThat(result.getValidationWarnings()).containsExactly(warning);
    }

    @Test
    @DisplayName("Runnable metrics are the enabled and valid ones that are also valid in the suite's context")
    void findAllEnabledAndValid_filtersByContextValidity() {
        AggregatedMetricDefinition runnable =
                AggregatedMetricDefinition.builder().id(UUID.randomUUID()).build();
        AggregatedMetricDefinition unresolvedHere =
                AggregatedMetricDefinition.builder().id(UUID.randomUUID()).build();
        when(repository.findAllEnabledAndValidAggregatedByTestSuiteId(SUITE_ID))
                .thenReturn(List.of(runnable, unresolvedHere));
        TestSuite suite = TestSuite.builder().id(SUITE_ID).build();
        when(suiteProvider.getSuite(SUITE_ID)).thenReturn(suite);
        SuiteMetricContext context = new SuiteMetricContext("[]", "[]");
        when(contextValidator.contextOf(suite)).thenReturn(context);
        when(contextValidator.validate(runnable, context))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());
        when(contextValidator.validate(unresolvedHere, context))
                .thenReturn(ValidationResult.builder()
                        .valid(false)
                        .warnings(List.of())
                        .build());

        assertThat(service.findAllEnabledAndValidAggregatedByTestSuiteId(SUITE_ID))
                .containsExactly(runnable);
    }

    @Test
    @DisplayName("A name duplicated across attached sets is skipped for the run, both occurrences")
    void findAllEnabledAndValid_skipsDuplicatedNames() {
        AggregatedMetricDefinition runnable = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .name("Relevance")
                .build();
        AggregatedMetricDefinition duplicateA = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .name("Faithfulness")
                .build();
        AggregatedMetricDefinition duplicateB = AggregatedMetricDefinition.builder()
                .id(UUID.randomUUID())
                .name("FAITHFULNESS")
                .build();
        when(repository.findAllEnabledAndValidAggregatedByTestSuiteId(SUITE_ID))
                .thenReturn(List.of(runnable, duplicateA, duplicateB));
        when(collisionChecker.findDuplicateNames(SUITE_ID)).thenReturn(List.of("faithfulness"));
        TestSuite suite = TestSuite.builder().id(SUITE_ID).build();
        when(suiteProvider.getSuite(SUITE_ID)).thenReturn(suite);
        SuiteMetricContext context = new SuiteMetricContext("[]", "[]");
        when(contextValidator.contextOf(suite)).thenReturn(context);
        when(contextValidator.validate(runnable, context))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());

        assertThat(service.findAllEnabledAndValidAggregatedByTestSuiteId(SUITE_ID))
                .containsExactly(runnable);
    }

    @Test
    @DisplayName("A suite without candidate metrics needs no context lookup")
    void findAllEnabledAndValid_noCandidates_skipsContext() {
        when(repository.findAllEnabledAndValidAggregatedByTestSuiteId(SUITE_ID)).thenReturn(List.of());

        assertThat(service.findAllEnabledAndValidAggregatedByTestSuiteId(SUITE_ID))
                .isEmpty();

        verify(suiteProvider, never()).getSuite(any());
    }

    @Test
    @DisplayName("listAggregated maps every metric of the union")
    void listAggregated_mapsEveryRepositoryResult() {
        AggregatedMetricDefinition first =
                AggregatedMetricDefinition.builder().id(UUID.randomUUID()).build();
        AggregatedMetricDefinition second =
                AggregatedMetricDefinition.builder().id(UUID.randomUUID()).build();
        AggregatedMetricDefinitionResponseDto firstDto = AggregatedMetricDefinitionResponseDto.builder()
                .id(first.getId())
                .build();
        AggregatedMetricDefinitionResponseDto secondDto = AggregatedMetricDefinitionResponseDto.builder()
                .id(second.getId())
                .build();
        when(repository.findAllAggregatedByTestSuiteId(SUITE_ID)).thenReturn(List.of(first, second));
        when(mapper.toAggregatedDto(first, SUITE_ID)).thenReturn(firstDto);
        when(mapper.toAggregatedDto(second, SUITE_ID)).thenReturn(secondDto);

        assertThat(service.listAggregated(SUITE_ID)).containsExactly(firstDto, secondDto);
    }

    @Test
    @DisplayName("Names are those of the whole union")
    void findNames_delegatesToUnionQuery() {
        when(repository.findNamesByTestSuiteId(SUITE_ID)).thenReturn(Set.of("A", "B"));

        assertThat(service.findNamesByTestSuiteId(SUITE_ID)).containsExactlyInAnyOrder("A", "B");
    }

    private void stubReadInContext(UUID metricId, boolean valid) {
        stubReadInContext(TestSuiteMetricDefinition.builder().id(metricId).build(), valid);
    }

    private void stubReadInContext(TestSuiteMetricDefinition entity, boolean valid) {
        org.mockito.Mockito.lenient()
                .when(repository.findByIdAndTestSuiteId(entity.getId(), SUITE_ID))
                .thenReturn(Optional.of(entity));
        when(mapper.toDto(entity, SUITE_ID))
                .thenReturn(TestSuiteMetricDefinitionResponseDto.builder()
                        .id(entity.getId())
                        .valid(valid)
                        .build());
        TestSuite suite = TestSuite.builder().id(SUITE_ID).build();
        when(suiteProvider.getSuite(SUITE_ID)).thenReturn(suite);
        when(repository.findAllAggregatedByTestSuiteId(SUITE_ID)).thenReturn(List.of());
        when(contextValidator.validateAll(suite, List.of())).thenReturn(Map.of());
    }

    private static MetricSet set(UUID id) {
        return MetricSet.builder()
                .id(id)
                .visibility(MetricSetVisibility.PRIVATE)
                .build();
    }
}
