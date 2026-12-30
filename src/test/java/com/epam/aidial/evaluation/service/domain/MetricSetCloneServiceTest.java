package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.configuration.properties.validation.RevalidationProperties;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetCloneRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.InvalidOperationException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.mapper.MetricSetMapper;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@DisplayName("MetricSetCloneService")
@ExtendWith(MockitoExtension.class)
class MetricSetCloneServiceTest {

    @Mock
    private MetricSetRepository metricSetRepository;

    @Mock
    private TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    @Mock
    private MetricSetService metricSetService;

    @Mock
    private MetricSetSuiteProvider suiteProvider;

    @Mock
    private MetricNameCollisionChecker collisionChecker;

    @Mock
    private MetricSetFileRefGuard fileRefGuard;

    @Mock
    private AuthorResolver authorResolver;

    @Mock
    private RevalidationProperties revalidationProperties;

    @Mock
    private TransactionTimestampContext transactionTimestampContext;

    private MetricSetCloneService service;

    private final UUID suiteId = UUID.randomUUID();
    private final UUID publicSetId = UUID.randomUUID();
    private final UUID privateSetId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        lenient().when(revalidationProperties.getBatchSize()).thenReturn(10);
        lenient().when(transactionTimestampContext.getTimestamp()).thenReturn(5_000L);
        lenient().when(authorResolver.getCreatedBy(any())).thenReturn("user");
        service = new MetricSetCloneService(
                metricSetRepository,
                metricDefinitionRepository,
                metricSetService,
                suiteProvider,
                collisionChecker,
                fileRefGuard,
                new MetricSetMapper(),
                authorResolver,
                revalidationProperties,
                transactionTimestampContext);
    }

    // ------------------------------------------------------------------ detach

    @Test
    @DisplayName("detach with no private set creates one, copies the metrics into it and unattaches the PUBLIC set")
    void detach_withoutPrivateSet_createsPrivateSetAndCopies() {
        stubAttachedPublicSet();
        when(metricSetService.findOrCreatePrivateSet(suiteId, null)).thenReturn(privateSet());
        stubSourceMetrics(publicSetId, metric("Faithfulness"), metric("Relevance"));

        service.detach(suiteId, publicSetId, null);

        final List<TestSuiteMetricDefinition> copies = capturedInserts();
        assertThat(copies).extracting(TestSuiteMetricDefinition::getName).containsExactly("Faithfulness", "Relevance");
        assertThat(copies).allSatisfy(copy -> assertThat(copy.getMetricSetId()).isEqualTo(privateSetId));
        verify(fileRefGuard).assertSetCopyableInto(publicSetId, suiteId);
        verify(metricSetRepository).detach(suiteId, publicSetId);
        verify(metricSetRepository).bumpVersion(privateSetId, null);
        verify(suiteProvider).refreshScoreWarnings(suiteId);
        verify(suiteProvider).bumpVersion(suiteId, null);
    }

    @Test
    @DisplayName("detach copies into the suite's private set obtained through the race-safe find-or-create")
    void detach_withPrivateSet_mergesIntoIt() {
        stubAttachedPublicSet();
        when(metricSetService.findOrCreatePrivateSet(suiteId, null)).thenReturn(privateSet());
        stubSourceMetrics(publicSetId, metric("M2"));

        service.detach(suiteId, publicSetId, null);

        verify(metricSetService, never()).createPrivateSetFor(any(), any());
        assertThat(capturedInserts()).singleElement().satisfies(copy -> {
            assertThat(copy.getName()).isEqualTo("M2");
            assertThat(copy.getMetricSetId()).isEqualTo(privateSetId);
        });
        verify(metricSetRepository).detach(suiteId, publicSetId);
    }

    @Test
    @DisplayName("detach with a name collision changes nothing")
    void detach_collision_changesNothing() {
        stubAttachedPublicSet();
        when(metricDefinitionRepository.findNamesByMetricSetIds(Set.of(publicSetId)))
                .thenReturn(Set.of("M1"));
        doThrow(new MetricSetRuleException(MetricSetErrorCode.METRIC_NAME_COLLISION, "collides"))
                .when(collisionChecker)
                .assertNamesFreeInSuite(eq(suiteId), any(), eq(Set.of(publicSetId)));

        assertThatThrownBy(() -> service.detach(suiteId, publicSetId, null))
                .isInstanceOf(MetricSetRuleException.class)
                .extracting(e -> ((MetricSetRuleException) e).getErrorCode())
                .isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION);

        verify(metricDefinitionRepository, never()).batchInsert(any(), anyLong());
        verify(metricSetRepository, never()).detach(any(), any());
        verify(metricSetService, never()).findOrCreatePrivateSet(any(), any());
    }

    @Test
    @DisplayName("detach of a set whose metrics reference another suite's files changes nothing")
    void detach_foreignSuiteFileReference_changesNothing() {
        stubAttachedPublicSet();
        doThrow(new MetricSetRuleException(MetricSetErrorCode.SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET, "file"))
                .when(fileRefGuard)
                .assertSetCopyableInto(publicSetId, suiteId);

        assertThatThrownBy(() -> service.detach(suiteId, publicSetId, null))
                .isInstanceOf(MetricSetRuleException.class)
                .extracting(e -> ((MetricSetRuleException) e).getErrorCode())
                .isEqualTo(MetricSetErrorCode.SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET);

        verify(metricSetService, never()).findOrCreatePrivateSet(any(), any());
        verify(metricDefinitionRepository, never()).batchInsert(any(), anyLong());
        verify(metricSetRepository, never()).detach(any(), any());
    }

    @Test
    @DisplayName("detach rejects a PRIVATE set and a set that is not attached")
    void detach_privateOrNotAttached_isRejected() {
        when(suiteProvider.getSuite(suiteId)).thenReturn(null);
        when(metricSetRepository.findById(privateSetId)).thenReturn(Optional.of(privateSet()));

        assertThatThrownBy(() -> service.detach(suiteId, privateSetId, null))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("PRIVATE");

        when(metricSetRepository.findById(publicSetId)).thenReturn(Optional.of(publicSet()));
        when(metricSetRepository.isAttached(suiteId, publicSetId)).thenReturn(false);

        assertThatThrownBy(() -> service.detach(suiteId, publicSetId, null))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("not attached");
        verify(metricSetRepository, never()).detach(any(), any());
    }

    // ------------------------------------------------------------------ cloneSet

    @Test
    @DisplayName("cloneSet without bindToSuiteId creates a PUBLIC copy named '<source> (clone)' and leaves the source")
    void cloneSet_public_derivesName() {
        final MetricSet source = publicSet();
        when(metricSetRepository.findById(publicSetId)).thenReturn(Optional.of(source));
        when(metricSetRepository.existsPublicByNameIgnoreCase("RAG quality (clone)"))
                .thenReturn(false);
        when(metricSetRepository.create(any())).thenAnswer(inv -> inv.getArgument(0));
        stubSourceMetrics(publicSetId, metric("M1"));

        final MetricSetResponseDto result = service.cloneSet(publicSetId, new MetricSetCloneRequestDto(), null);

        assertThat(result.getName()).isEqualTo("RAG quality (clone)");
        assertThat(result.getVisibility()).isEqualTo(MetricSetVisibility.PUBLIC);
        assertThat(result.getId()).isNotEqualTo(publicSetId);
        assertThat(capturedInserts()).singleElement().satisfies(copy -> {
            assertThat(copy.getMetricSetId()).isEqualTo(result.getId());
            assertThat(copy.getName()).isEqualTo("M1");
        });
        verify(fileRefGuard).assertSetShareable(publicSetId);
        verify(metricSetRepository, never()).update(any());
    }

    @Test
    @DisplayName("cloneSet as a PUBLIC copy of a set with suite file references creates nothing")
    void cloneSet_public_suiteFileReference_createsNothing() {
        when(metricSetRepository.findById(privateSetId)).thenReturn(Optional.of(privateSet()));
        doThrow(new MetricSetRuleException(MetricSetErrorCode.SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET, "file"))
                .when(fileRefGuard)
                .assertSetShareable(privateSetId);

        assertThatThrownBy(() -> service.cloneSet(privateSetId, new MetricSetCloneRequestDto(), null))
                .isInstanceOf(MetricSetRuleException.class);

        verify(metricSetRepository, never()).create(any());
        verify(metricDefinitionRepository, never()).batchInsert(any(), anyLong());
    }

    @Test
    @DisplayName("cloneSet counts up the derived name while a PUBLIC set already uses it")
    void cloneSet_public_countsUpOnNameClash() {
        when(metricSetRepository.findById(publicSetId)).thenReturn(Optional.of(publicSet()));
        when(metricSetRepository.existsPublicByNameIgnoreCase("RAG quality (clone)"))
                .thenReturn(true);
        when(metricSetRepository.existsPublicByNameIgnoreCase("RAG quality (clone 2)"))
                .thenReturn(false);
        when(metricSetRepository.create(any())).thenAnswer(inv -> inv.getArgument(0));

        final MetricSetResponseDto result = service.cloneSet(publicSetId, new MetricSetCloneRequestDto(), null);

        assertThat(result.getName()).isEqualTo("RAG quality (clone 2)");
    }

    @Test
    @DisplayName("cloneSet with bindToSuiteId merges into the suite's private set and returns it")
    void cloneSet_bound_mergesIntoPrivateSet() {
        when(metricSetRepository.findById(publicSetId)).thenReturn(Optional.of(publicSet()));
        when(metricSetRepository.findAttachedPrivateSet(suiteId)).thenReturn(Optional.empty());
        when(metricSetService.findOrCreatePrivateSet(suiteId, null)).thenReturn(privateSet());
        when(metricSetRepository.findById(privateSetId)).thenReturn(Optional.of(privateSet()));
        stubSourceMetrics(publicSetId, metric("M1"));

        final MetricSetResponseDto result = service.cloneSet(
                publicSetId,
                MetricSetCloneRequestDto.builder().bindToSuiteId(suiteId).build(),
                null);

        assertThat(result.getId()).isEqualTo(privateSetId);
        verify(collisionChecker).assertNamesFreeInSuite(eq(suiteId), any(), eq(Set.of()));
        verify(fileRefGuard).assertSetCopyableInto(publicSetId, suiteId);
        // The suite gained a private set, so its attachments (and ETag) changed.
        verify(suiteProvider).bumpVersion(suiteId, null);
        verify(metricSetRepository, never()).create(any());
        assertThat(capturedInserts())
                .singleElement()
                .satisfies(copy -> assertThat(copy.getMetricSetId()).isEqualTo(privateSetId));
    }

    // ------------------------------------------------------------------ suite clone

    @Test
    @DisplayName("planSuiteClone without override shares the PUBLIC sets and plans a copy of the PRIVATE set")
    void planSuiteClone_default_splitsPublicAndPrivate() {
        when(metricSetRepository.findAttachedSets(suiteId)).thenReturn(List.of(publicSet(), privateSet()));

        final MetricSetCloneService.SuiteCloneSets plan = service.planSuiteClone(suiteId, null);

        assertThat(plan.publicSetIds()).containsExactly(publicSetId);
        assertThat(plan.privateSourceSetId()).isEqualTo(privateSetId);
    }

    @Test
    @DisplayName("planSuiteClone with an override replaces only the PUBLIC sets and still copies the PRIVATE set")
    void planSuiteClone_override_replacesPublicSetsOnly() {
        final UUID otherPublic = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(suiteId)).thenReturn(List.of(publicSet(), privateSet()));
        when(metricSetRepository.findAllByIds(any()))
                .thenReturn(List.of(MetricSet.builder()
                        .id(otherPublic)
                        .name("other")
                        .visibility(MetricSetVisibility.PUBLIC)
                        .build()));

        final MetricSetCloneService.SuiteCloneSets plan = service.planSuiteClone(suiteId, List.of(otherPublic));

        assertThat(plan.publicSetIds()).containsExactly(otherPublic);
        assertThat(plan.privateSourceSetId()).isEqualTo(privateSetId);
    }

    @Test
    @DisplayName("planSuiteClone rejects a listed PRIVATE set, an unknown set and duplicate ids")
    void planSuiteClone_invalidOverride_isRejected() {
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of(privateSet()));
        assertThatThrownBy(() -> service.planSuiteClone(suiteId, List.of(privateSetId)))
                .isInstanceOf(MetricSetRuleException.class)
                .extracting(e -> ((MetricSetRuleException) e).getErrorCode())
                .isEqualTo(MetricSetErrorCode.PRIVATE_METRIC_SET_ALREADY_ATTACHED);

        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.planSuiteClone(suiteId, List.of(publicSetId)))
                .isInstanceOf(EntityNotFoundException.class);

        assertThatThrownBy(() -> service.planSuiteClone(suiteId, List.of(publicSetId, publicSetId)))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("duplicates");
    }

    @Test
    @DisplayName(
            "applySuiteClone attaches PUBLIC sets, copies the PRIVATE set rewriting file refs and checks collisions")
    void applySuiteClone_attachesAndCopiesWithRewrite() {
        final UUID newSuiteId = UUID.randomUUID();
        final String sourcePrefix = "@ef/suites/" + suiteId + "/";
        final String targetPrefix = "@ef/suites/" + newSuiteId + "/";
        when(metricSetRepository.findAllByIds(List.of(publicSetId))).thenReturn(List.of(publicSet()));
        when(metricSetService.createPrivateSetFor(newSuiteId, "author")).thenReturn(privateSet());
        final TestSuiteMetricDefinition withRef = metric("M1");
        withRef.setConfigBindings("[{\"value\":\"" + sourcePrefix + "cfg.json\"}]");
        withRef.setInputBindings(null);
        withRef.setCondition("$data.turn.index = 0");
        withRef.setValid(false);
        withRef.setValidationWarnings("[{\"code\":\"REQUIRED\"}]");
        stubSourceMetrics(privateSetId, withRef);

        final List<UUID> attached = service.applySuiteClone(
                new MetricSetCloneService.SuiteCloneSets(List.of(publicSetId), privateSetId),
                newSuiteId,
                sourcePrefix,
                targetPrefix,
                "author");

        assertThat(attached).containsExactlyInAnyOrder(publicSetId, privateSetId);
        verify(metricSetRepository).attach(newSuiteId, publicSetId);
        verify(collisionChecker).assertNoCollisionAcross(eq(newSuiteId), any());
        assertThat(capturedInserts()).singleElement().satisfies(copy -> {
            assertThat(copy.getId()).isNotEqualTo(withRef.getId());
            assertThat(copy.getConfigBindings()).contains(targetPrefix).doesNotContain(sourcePrefix);
            assertThat(copy.getInputBindings()).isNull();
            assertThat(copy.getCondition()).isEqualTo("$data.turn.index = 0");
            assertThat(copy.isValid()).isFalse();
            assertThat(copy.getValidationWarnings()).isEqualTo("[{\"code\":\"REQUIRED\"}]");
        });
    }

    @Test
    @DisplayName("applySuiteClone with a PUBLIC set that disappeared is a 404")
    void applySuiteClone_missingPublicSet_is404() {
        when(metricSetRepository.findAllByIds(List.of(publicSetId))).thenReturn(List.of());

        assertThatThrownBy(() -> service.applySuiteClone(
                        new MetricSetCloneService.SuiteCloneSets(List.of(publicSetId), null),
                        UUID.randomUUID(),
                        "a",
                        "b",
                        "author"))
                .isInstanceOf(EntityNotFoundException.class);
        verify(metricSetRepository, never()).attach(any(), any());
    }

    // ------------------------------------------------------------------ helpers

    private void stubAttachedPublicSet() {
        when(suiteProvider.getSuite(suiteId)).thenReturn(null);
        when(metricSetRepository.findById(publicSetId)).thenReturn(Optional.of(publicSet()));
        when(metricSetRepository.isAttached(suiteId, publicSetId)).thenReturn(true);
        lenient()
                .when(metricDefinitionRepository.findNamesByMetricSetIds(Set.of(publicSetId)))
                .thenReturn(Set.of());
    }

    private void stubSourceMetrics(UUID setId, TestSuiteMetricDefinition... metrics) {
        when(metricDefinitionRepository.findBatchByMetricSetId(eq(setId), eq(0), anyInt()))
                .thenReturn(List.of(metrics));
        lenient()
                .when(metricDefinitionRepository.findBatchByMetricSetId(eq(setId), eq(metrics.length), anyInt()))
                .thenReturn(List.of());
    }

    private List<TestSuiteMetricDefinition> capturedInserts() {
        @SuppressWarnings("unchecked")
        final ArgumentCaptor<List<TestSuiteMetricDefinition>> captor = ArgumentCaptor.forClass(List.class);
        verify(metricDefinitionRepository).batchInsert(captor.capture(), eq(5_000L));
        return captor.getValue();
    }

    private MetricSet publicSet() {
        return MetricSet.builder()
                .id(publicSetId)
                .name("RAG quality")
                .description("shared")
                .visibility(MetricSetVisibility.PUBLIC)
                .version(3L)
                .build();
    }

    private MetricSet privateSet() {
        return MetricSet.builder()
                .id(privateSetId)
                .name("METRIC_SET_" + privateSetId)
                .visibility(MetricSetVisibility.PRIVATE)
                .version(0L)
                .build();
    }

    private static TestSuiteMetricDefinition metric(String name) {
        return TestSuiteMetricDefinition.builder()
                .id(UUID.randomUUID())
                .metricDeclarationId(UUID.randomUUID())
                .metricDeclarationVersionId(UUID.randomUUID())
                .name(name)
                .enabled(true)
                .valid(true)
                .validationWarnings("[]")
                .build();
    }
}
