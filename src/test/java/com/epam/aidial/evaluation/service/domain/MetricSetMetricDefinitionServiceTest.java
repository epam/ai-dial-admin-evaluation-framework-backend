package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.MetricDeclarationVersion;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.MetricDeclarationVersionRepository;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.util.ValidationWarningsSerializer;
import com.epam.aidial.evaluation.service.domain.dto.MetricDefinitionWriteResult;
import com.epam.aidial.evaluation.service.domain.dto.MetricParameterBindingDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMetricDefinitionMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("MetricSetMetricDefinitionService")
class MetricSetMetricDefinitionServiceTest {

    private static final UUID SET_ID = UUID.randomUUID();
    private static final UUID DECLARATION_ID = UUID.randomUUID();
    private static final UUID VERSION_ID = UUID.randomUUID();

    @Mock
    private TestSuiteMetricDefinitionRepository repository;

    @Mock
    private MetricSetRepository metricSetRepository;

    @Mock
    private MetricDeclarationVersionRepository metricDeclarationVersionRepository;

    @Mock
    private TestSuiteMetricDefinitionMapper mapper;

    @Mock
    private SortParser sortParser;

    @Mock
    private FilterParser filterParser;

    @Mock
    private MetricDefinitionValidationService metricDefinitionValidationService;

    @Mock
    private ValidationWarningsSerializer warningsSerializer;

    @Mock
    private ConditionExpressionEvaluator conditionExpressionEvaluator;

    @Mock
    private MetricNameCollisionChecker collisionChecker;

    @Mock
    private MetricSetUsageChecker usageChecker;

    @Mock
    private MetricSetDependents dependents;

    @Mock
    private MetricSetFileRefGuard fileRefGuard;

    @Mock
    private SuiteMetricContextValidator contextValidator;

    private MetricSetMetricDefinitionService service;

    @BeforeEach
    void setUp() {
        service = new MetricSetMetricDefinitionService(
                repository,
                metricSetRepository,
                metricDeclarationVersionRepository,
                mapper,
                sortParser,
                filterParser,
                metricDefinitionValidationService,
                warningsSerializer,
                conditionExpressionEvaluator,
                collisionChecker,
                usageChecker,
                dependents,
                fileRefGuard,
                contextValidator);
    }

    @Test
    @DisplayName("Create checks the name, stores the context-free validation, bumps the version")
    void create_checksSavesAndBumpsVersion() {
        stubValidSetAndVersion();
        TestSuiteMetricDefinition entity = new TestSuiteMetricDefinition();
        entity.setId(UUID.randomUUID());
        when(mapper.toEntityForSet(any(), any())).thenReturn(entity);
        when(repository.save(entity)).thenReturn(entity);
        when(repository.findByIdAndMetricSetId(entity.getId(), SET_ID)).thenReturn(Optional.of(entity));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");

        service.create(SET_ID, request("Faithfulness"), null);

        var order = inOrder(collisionChecker, repository, metricSetRepository);
        order.verify(collisionChecker).assertNameFreeForWrite(SET_ID, "Faithfulness");
        order.verify(repository).save(entity);
        order.verify(metricSetRepository).bumpVersion(SET_ID, null);
        assertThat(entity.isValid()).isTrue();
        assertThat(entity.getValidationWarnings()).isEqualTo("[]");
    }

    @Test
    @DisplayName("A PUBLIC set is name-checked on write like a PRIVATE one, and its bindings must be shareable")
    void create_publicSet_nameCheckedAndShareable() {
        stubValidSetAndVersion();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(publicSet()));
        TestSuiteMetricDefinition entity = new TestSuiteMetricDefinition();
        entity.setId(UUID.randomUUID());
        entity.setName("Faithfulness");
        entity.setInputBindings("[]");
        when(mapper.toEntityForSet(any(), any())).thenReturn(entity);
        when(repository.save(entity)).thenReturn(entity);
        when(repository.findByIdAndMetricSetId(entity.getId(), SET_ID)).thenReturn(Optional.of(entity));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");

        service.create(SET_ID, request("Faithfulness"), null);

        verify(collisionChecker).assertNameFreeForWrite(SET_ID, "Faithfulness");
        verify(fileRefGuard).assertShareable("Faithfulness", null, "[]");
        verify(repository).save(entity);
    }

    @Test
    @DisplayName("A suite file reference in a PUBLIC set's metric is refused before anything is saved")
    void create_publicSet_suiteFileReference_refused() {
        stubValidSetAndVersion();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(publicSet()));
        TestSuiteMetricDefinition entity = new TestSuiteMetricDefinition();
        entity.setName("Faithfulness");
        when(mapper.toEntityForSet(any(), any())).thenReturn(entity);
        doThrow(new MetricSetRuleException(MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET, "file"))
                .when(fileRefGuard)
                .assertShareable(any(), any(), any());

        assertThatThrownBy(() -> service.create(SET_ID, request("Faithfulness"), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET));

        verify(repository, never()).save(any());
        verify(metricSetRepository, never()).bumpVersion(any(), any());
    }

    @Test
    @DisplayName("A PRIVATE set's metric is not checked for suite file references")
    void create_privateSet_fileRefsNotGuarded() {
        stubValidSetAndVersion();
        TestSuiteMetricDefinition entity = new TestSuiteMetricDefinition();
        entity.setId(UUID.randomUUID());
        when(mapper.toEntityForSet(any(), any())).thenReturn(entity);
        when(repository.save(entity)).thenReturn(entity);
        when(repository.findByIdAndMetricSetId(entity.getId(), SET_ID)).thenReturn(Optional.of(entity));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");

        service.create(SET_ID, request("Faithfulness"), null);

        verify(fileRefGuard, never()).assertShareable(any(), any(), any());
    }

    @Test
    @DisplayName("A stale If-Match is a version conflict before any validation or write")
    void create_staleIfMatch_conflict() {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder()
                        .id(SET_ID)
                        .visibility(MetricSetVisibility.PRIVATE)
                        .version(5L)
                        .build()));

        assertThatThrownBy(() -> service.create(SET_ID, request("Faithfulness"), 4L))
                .isInstanceOf(VersionConflictException.class);

        verify(repository, never()).save(any());
        verify(metricSetRepository, never()).bumpVersion(any(), any());
    }

    @Test
    @DisplayName("A matching If-Match guards the version bump, and the new set version is returned")
    void update_matchingIfMatch_guardsBumpAndReturnsVersion() {
        stubValidSetAndVersion(5L);
        TestSuiteMetricDefinition existing = new TestSuiteMetricDefinition();
        existing.setId(UUID.randomUUID());
        existing.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(existing.getId(), SET_ID)).thenReturn(Optional.of(existing));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");
        when(metricSetRepository.bumpVersion(SET_ID, 5L)).thenReturn(6L);

        final MetricDefinitionWriteResult result =
                service.update(SET_ID, existing.getId(), request("Faithfulness"), 5L);

        assertThat(result.metricSetVersion()).isEqualTo(6L);
        verify(metricSetRepository).bumpVersion(SET_ID, 5L);
    }

    @Test
    @DisplayName("A concurrent write between the If-Match check and the bump is a version conflict")
    void delete_concurrentWriteAfterCheck_conflict() {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder()
                        .id(SET_ID)
                        .visibility(MetricSetVisibility.PRIVATE)
                        .version(5L)
                        .build()));
        final UUID id = UUID.randomUUID();
        when(repository.findByIdAndMetricSetId(id, SET_ID)).thenReturn(Optional.of(new TestSuiteMetricDefinition()));
        when(metricSetRepository.bumpVersion(SET_ID, 5L)).thenThrow(new OptimisticLockException("conflict"));

        assertThatThrownBy(() -> service.delete(SET_ID, id, 5L)).isInstanceOf(VersionConflictException.class);

        verify(dependents, never()).refreshScoreWarnings(any());
    }

    @Test
    @DisplayName("A name collision with another set of a dependent suite creates nothing")
    void create_nameCollision_savesNothing() {
        stubValidSetAndVersion();
        doThrow(new MetricSetRuleException(MetricSetErrorCode.METRIC_NAME_COLLISION, "collision"))
                .when(collisionChecker)
                .assertNameFreeForWrite(SET_ID, "Faithfulness");

        assertThatThrownBy(() -> service.create(SET_ID, request("Faithfulness"), null))
                .isInstanceOf(MetricSetRuleException.class);

        verify(repository, never()).save(any());
        verify(metricSetRepository, never()).bumpVersion(any(), any());
    }

    @Test
    @DisplayName("Create in an unknown set is a 404 before any validation or name check")
    void create_unknownSet_notFound() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(SET_ID, request("Faithfulness"), null))
                .isInstanceOf(EntityNotFoundException.class);

        verify(collisionChecker, never()).assertNameFreeForWrite(any(), any());
    }

    @Test
    @DisplayName("A declaration version that does not belong to the declaration is a 404")
    void create_versionMismatch_notFound() {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder().id(SET_ID).build()));
        when(metricDeclarationVersionRepository.findByIdAndMetricDeclarationId(VERSION_ID, DECLARATION_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(SET_ID, request("Faithfulness"), null))
                .isInstanceOf(EntityNotFoundException.class);

        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Duplicate binding properties are rejected as a validation error")
    void create_duplicateBindingProperty_rejected() {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder().id(SET_ID).build()));
        when(metricDeclarationVersionRepository.findByIdAndMetricDeclarationId(VERSION_ID, DECLARATION_ID))
                .thenReturn(Optional.of(new MetricDeclarationVersion()));
        TestSuiteMetricDefinitionRequestDto dto = request("Faithfulness");
        dto.setInputBindings(List.of(
                MetricParameterBindingDto.builder().property("p").build(),
                MetricParameterBindingDto.builder().property("p").build()));

        assertThatThrownBy(() -> service.create(SET_ID, dto, null)).isInstanceOf(ValidationException.class);

        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Renaming a metric to a different name re-checks collisions; keeping the name does not")
    void update_collisionCheckedOnlyOnRename() {
        stubValidSetAndVersion();
        TestSuiteMetricDefinition existing = new TestSuiteMetricDefinition();
        existing.setId(UUID.randomUUID());
        existing.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(existing.getId(), SET_ID)).thenReturn(Optional.of(existing));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");

        service.update(SET_ID, existing.getId(), request("faithfulness"), null);
        verify(collisionChecker, never()).assertNameFreeForWrite(any(), any());

        service.update(SET_ID, existing.getId(), request("Relevance"), null);
        verify(collisionChecker).assertNameFreeForWrite(SET_ID, "Relevance");
    }

    @Test
    @DisplayName("Delete removes the metric, keeps the set and bumps its version")
    void delete_removesMetricAndBumpsVersion() {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder().id(SET_ID).build()));
        UUID id = UUID.randomUUID();
        when(repository.findByIdAndMetricSetId(id, SET_ID)).thenReturn(Optional.of(new TestSuiteMetricDefinition()));

        service.delete(SET_ID, id, null);

        verify(repository).deleteById(id);
        verify(metricSetRepository).bumpVersion(SET_ID, null);
        verify(metricSetRepository, never()).deleteById(any());
    }

    @Test
    @DisplayName("Deleting a metric of a PUBLIC set is refused while an attached suite's score references it")
    void delete_publicSetMetricInUse_refusedAndKeptIntact() {
        final UUID id = UUID.randomUUID();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(publicSet()));
        TestSuiteMetricDefinition metric = new TestSuiteMetricDefinition();
        metric.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(id, SET_ID)).thenReturn(Optional.of(metric));
        doThrow(new MetricSetRuleException(MetricSetErrorCode.METRIC_SET_METRIC_IN_USE, "in use"))
                .when(usageChecker)
                .assertNotReferenced(SET_ID, Set.of("Faithfulness"));

        assertThatThrownBy(() -> service.delete(SET_ID, id, null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_SET_METRIC_IN_USE));

        verify(repository, never()).deleteById(any());
        verify(metricSetRepository, never()).bumpVersion(any(), any());
    }

    @Test
    @DisplayName("The in-use guard runs before the metric is deleted, then the dependents are refreshed")
    void delete_guardsThenDeletesThenRefreshes() {
        final UUID id = UUID.randomUUID();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(publicSet()));
        TestSuiteMetricDefinition metric = new TestSuiteMetricDefinition();
        metric.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(id, SET_ID)).thenReturn(Optional.of(metric));

        service.delete(SET_ID, id, null);

        var order = inOrder(usageChecker, repository, dependents);
        order.verify(usageChecker).assertNotReferenced(SET_ID, Set.of("Faithfulness"));
        order.verify(repository).deleteById(id);
        order.verify(dependents).refreshScoreWarnings(SET_ID);
    }

    @Test
    @DisplayName("A PRIVATE set's metrics are not guarded, and the owning suite is refreshed instead")
    void delete_privateSet_notGuardedButRefreshed() {
        final UUID id = UUID.randomUUID();
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder()
                        .id(SET_ID)
                        .visibility(MetricSetVisibility.PRIVATE)
                        .build()));
        TestSuiteMetricDefinition metric = new TestSuiteMetricDefinition();
        metric.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(id, SET_ID)).thenReturn(Optional.of(metric));

        service.delete(SET_ID, id, null);

        verify(usageChecker, never()).assertNotReferenced(any(), any());
        verify(dependents).refreshScoreWarnings(SET_ID);
    }

    @Test
    @DisplayName("Renaming a metric of a PUBLIC set guards the old name; a case-only change is a rename too")
    void update_rename_guardsOldNameOnPublicSet() {
        stubValidSetAndVersion();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(publicSet()));
        TestSuiteMetricDefinition existing = new TestSuiteMetricDefinition();
        existing.setId(UUID.randomUUID());
        existing.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(existing.getId(), SET_ID)).thenReturn(Optional.of(existing));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");

        service.update(SET_ID, existing.getId(), request("faithfulness"), null);

        verify(usageChecker).assertNotReferenced(SET_ID, Set.of("Faithfulness"));
    }

    @Test
    @DisplayName("Updating without renaming does not consult the usage guard")
    void update_sameName_noGuard() {
        stubValidSetAndVersion();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(publicSet()));
        TestSuiteMetricDefinition existing = new TestSuiteMetricDefinition();
        existing.setId(UUID.randomUUID());
        existing.setName("Faithfulness");
        when(repository.findByIdAndMetricSetId(existing.getId(), SET_ID)).thenReturn(Optional.of(existing));
        when(warningsSerializer.serializeWarnings(any())).thenReturn("[]");

        service.update(SET_ID, existing.getId(), request("Faithfulness"), null);

        verify(usageChecker, never()).assertNotReferenced(any(), any());
        verify(dependents).refreshScoreWarnings(SET_ID);
    }

    @Test
    @DisplayName("A set-scoped read reports the suite-independent validity recomputed now, not the stored flag")
    void getById_reportsRecomputedSuiteIndependentValidity() {
        final UUID id = UUID.randomUUID();
        TestSuiteMetricDefinition stored =
                TestSuiteMetricDefinition.builder().id(id).build();
        when(repository.findByIdAndMetricSetId(id, SET_ID)).thenReturn(Optional.of(stored));
        when(mapper.toDto(stored))
                .thenReturn(TestSuiteMetricDefinitionResponseDto.builder()
                        .id(id)
                        .valid(false)
                        .build());
        AggregatedMetricDefinition aggregated =
                AggregatedMetricDefinition.builder().id(id).build();
        when(repository.findAggregatedByIds(List.of(id))).thenReturn(List.of(aggregated));
        when(contextValidator.validateSuiteIndependent(aggregated))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());

        TestSuiteMetricDefinitionResponseDto result = service.getById(SET_ID, id);

        assertThat(result.isValid()).isTrue();
        assertThat(result.getValidationWarnings()).isEmpty();
    }

    private static MetricSet publicSet() {
        return MetricSet.builder()
                .id(SET_ID)
                .visibility(MetricSetVisibility.PUBLIC)
                .build();
    }

    private void stubValidSetAndVersion() {
        stubValidSetAndVersion(0L);
    }

    private void stubValidSetAndVersion(long setVersion) {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(MetricSet.builder()
                        .id(SET_ID)
                        .visibility(MetricSetVisibility.PRIVATE)
                        .version(setVersion)
                        .build()));
        when(metricDeclarationVersionRepository.findByIdAndMetricDeclarationId(VERSION_ID, DECLARATION_ID))
                .thenReturn(Optional.of(new MetricDeclarationVersion()));
        when(metricDefinitionValidationService.validateWithoutSuiteContext(any(), any(), any(), any(), any()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());
    }

    private static TestSuiteMetricDefinitionRequestDto request(String name) {
        TestSuiteMetricDefinitionRequestDto dto = new TestSuiteMetricDefinitionRequestDto();
        dto.setName(name);
        dto.setMetricDeclarationId(DECLARATION_ID);
        dto.setMetricDeclarationVersionId(VERSION_ID);
        return dto;
    }
}
