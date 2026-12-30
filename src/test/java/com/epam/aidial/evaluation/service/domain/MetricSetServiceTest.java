package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.constants.ValidationConstants;
import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetPublishRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.InvalidOperationException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationException;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.MetricSetMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
@DisplayName("MetricSetService")
class MetricSetServiceTest {

    private static final UUID SET_ID = UUID.randomUUID();
    private static final UUID SUITE_ID = UUID.randomUUID();

    @Mock
    private MetricSetRepository metricSetRepository;

    @Mock
    private MetricSetSuiteProvider suiteProvider;

    @Mock
    private TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    @Mock
    private MetricNameCollisionChecker collisionChecker;

    @Mock
    private MetricSetFileRefGuard fileRefGuard;

    @Mock
    private AuthorResolver authorResolver;

    @Mock
    private SortParser sortParser;

    @Mock
    private FilterParser filterParser;

    @Mock
    private TransactionTimestampContext transactionTimestampContext;

    private MetricSetService service;

    @BeforeEach
    void setUp() {
        service = new MetricSetService(
                metricSetRepository,
                metricDefinitionRepository,
                suiteProvider,
                collisionChecker,
                fileRefGuard,
                new MetricSetMapper(),
                authorResolver,
                sortParser,
                filterParser,
                transactionTimestampContext);
    }

    @Test
    @DisplayName("Creating a PUBLIC set persists it and attaches nothing")
    void createPublic_persistsWithoutAttaching() {
        when(authorResolver.getCreatedBy(null)).thenReturn("author");
        when(metricSetRepository.create(any())).thenAnswer(inv -> {
            MetricSet set = inv.getArgument(0);
            set.setId(SET_ID);
            set.setVersion(0L);
            return set;
        });

        MetricSetResponseDto result = service.create(request(MetricSetVisibility.PUBLIC, null), null);

        assertThat(result.getId()).isEqualTo(SET_ID);
        assertThat(result.getVersion()).isZero();
        assertThat(result.getCreatedBy()).isEqualTo("author");
        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("Creating a PRIVATE set attaches it to the bound suite in the same call")
    void createPrivate_attachesToBoundSuite() {
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID)).thenReturn(Optional.empty());
        when(metricSetRepository.create(any())).thenAnswer(inv -> {
            MetricSet set = inv.getArgument(0);
            set.setId(SET_ID);
            return set;
        });

        service.create(request(MetricSetVisibility.PRIVATE, SUITE_ID), null);

        verify(suiteProvider).getSuite(SUITE_ID);
        verify(metricSetRepository).attach(SUITE_ID, SET_ID);
        verify(suiteProvider).bumpVersion(SUITE_ID, null);
    }

    @Test
    @DisplayName("Creating a second PRIVATE set for a suite is rejected before anything is created")
    void createPrivate_suiteAlreadyHasPrivateSet_rejected() {
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID))
                .thenReturn(Optional.of(set(UUID.randomUUID(), MetricSetVisibility.PRIVATE)));

        assertThatThrownBy(() -> service.create(request(MetricSetVisibility.PRIVATE, SUITE_ID), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.SUITE_ALREADY_HAS_PRIVATE_METRIC_SET));

        verify(metricSetRepository, never()).create(any());
    }

    @Test
    @DisplayName("PRIVATE without bindToSuiteId and PUBLIC with bindToSuiteId are rejected with their own codes")
    void create_visibilityBindingRules() {
        assertThatThrownBy(() -> service.create(request(MetricSetVisibility.PRIVATE, null), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.PRIVATE_METRIC_SET_REQUIRES_SUITE_BINDING));
        assertThatThrownBy(() -> service.create(request(MetricSetVisibility.PUBLIC, SUITE_ID), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.PUBLIC_METRIC_SET_FORBIDS_SUITE_BINDING));
    }

    @Test
    @DisplayName("A duplicate PUBLIC name on create surfaces as a unique-constraint violation")
    void create_duplicateName_mapsToUniqueViolation() {
        when(metricSetRepository.create(any())).thenThrow(uniqueViolation());

        assertThatThrownBy(() -> service.create(request(MetricSetVisibility.PUBLIC, null), null))
                .isInstanceOf(UniqueConstraintViolationException.class);
    }

    @Test
    @DisplayName("Update with a stale If-Match version is rejected and writes nothing")
    void update_staleVersion_conflict() {
        MetricSet existing = set(SET_ID, MetricSetVisibility.PUBLIC);
        existing.setVersion(3L);
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.update(SET_ID, request(MetricSetVisibility.PUBLIC, null), 2L))
                .isInstanceOf(VersionConflictException.class);

        verify(metricSetRepository, never()).update(any());
    }

    @Test
    @DisplayName("Update of an unknown set is a 404")
    void update_unknownSet_notFound() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(SET_ID, request(MetricSetVisibility.PUBLIC, null), 0L))
                .isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    @DisplayName("Deleting a PUBLIC set that suites use is rejected and deletes nothing")
    void deletePublic_withDependents_rejected() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PUBLIC)));
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(dependent("Suite A")));

        assertThatThrownBy(() -> service.delete(SET_ID))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("Suite A");

        verify(metricSetRepository, never()).deleteById(any());
    }

    @Test
    @DisplayName("Deleting a PUBLIC set without dependents deletes it")
    void deletePublic_withoutDependents_deletes() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PUBLIC)));
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of());

        service.delete(SET_ID);

        verify(metricSetRepository).deleteById(SET_ID);
    }

    @Test
    @DisplayName("Deleting a PRIVATE set detaches it, deletes it, then refreshes the suite and bumps its version")
    void deletePrivate_detachesDeletesAndRefreshes() {
        MetricSetDependent owner =
                MetricSetDependent.builder().id(SUITE_ID).name("Owner").build();
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(owner));

        service.delete(SET_ID);

        var order = inOrder(suiteProvider, metricSetRepository);
        order.verify(metricSetRepository).detach(SUITE_ID, SET_ID);
        order.verify(metricSetRepository).deleteById(SET_ID);
        order.verify(suiteProvider).refreshScoreWarnings(SUITE_ID);
        order.verify(suiteProvider).bumpVersion(SUITE_ID, null);
    }

    @Test
    @DisplayName("Publishing with a new name makes the set PUBLIC with that name")
    void publish_withName_updatesVisibilityAndName() {
        when(metricSetRepository.findById(SET_ID))
                .thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)))
                .thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PUBLIC)));
        when(transactionTimestampContext.getTimestamp()).thenReturn(9L);

        service.publish(
                SET_ID, MetricSetPublishRequestDto.builder().name("Renamed").build());

        verify(metricSetRepository)
                .updateVisibilityAndMetadata(
                        eq(SET_ID), eq(MetricSetVisibility.PUBLIC), eq("Renamed"), any(), eq(9L), eq(0L));
    }

    @Test
    @DisplayName("Publishing an already PUBLIC, unchanged set is a no-op")
    void publish_nothingChanges_noop() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PUBLIC)));

        service.publish(SET_ID, new MetricSetPublishRequestDto());

        verify(metricSetRepository, never())
                .updateVisibilityAndMetadata(any(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("Publishing under a name another PUBLIC set holds is a unique-constraint violation")
    void publish_duplicateName_mapsToUniqueViolation() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        when(transactionTimestampContext.getTimestamp()).thenReturn(9L);
        doThrow(uniqueViolation())
                .when(metricSetRepository)
                .updateVisibilityAndMetadata(any(), any(), any(), any(), anyLong(), anyLong());

        assertThatThrownBy(() -> service.publish(
                        SET_ID,
                        MetricSetPublishRequestDto.builder().name("Taken").build()))
                .isInstanceOf(UniqueConstraintViolationException.class);
    }

    @Test
    @DisplayName("Publishing a set that was edited concurrently is a version conflict")
    void publish_concurrentEdit_versionConflict() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        when(transactionTimestampContext.getTimestamp()).thenReturn(9L);
        doThrow(new OptimisticLockException("stale"))
                .when(metricSetRepository)
                .updateVisibilityAndMetadata(any(), any(), any(), any(), anyLong(), anyLong());

        assertThatThrownBy(() -> service.publish(SET_ID, new MetricSetPublishRequestDto()))
                .isInstanceOf(VersionConflictException.class);
    }

    @Test
    @DisplayName("A PRIVATE set whose metrics reference suite files cannot be published")
    void publish_suiteFileReference_refused() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        doThrow(new MetricSetRuleException(MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET, "file"))
                .when(fileRefGuard)
                .assertSetShareable(SET_ID);

        assertThatThrownBy(() -> service.publish(SET_ID, new MetricSetPublishRequestDto()))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET));

        verify(metricSetRepository, never())
                .updateVisibilityAndMetadata(any(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("Publishing is refused when the owning suite already has the maximum of PUBLIC sets")
    void publish_ownerAtPublicCap_refused() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(dependent("Owner")));
        final List<MetricSet> attached =
                new ArrayList<>(IntStream.range(0, ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS)
                        .mapToObj(i -> set(UUID.randomUUID(), MetricSetVisibility.PUBLIC))
                        .toList());
        attached.add(set(SET_ID, MetricSetVisibility.PRIVATE));
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(attached);

        assertThatThrownBy(() -> service.publish(SET_ID, new MetricSetPublishRequestDto()))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Owner");

        verify(metricSetRepository, never())
                .updateVisibilityAndMetadata(any(), any(), any(), any(), anyLong(), anyLong());
    }

    // ---------------------------------------------------------------- replaceAttachedPublicSets

    @Test
    @DisplayName("Replacing PUBLIC sets attaches the new ones, detaches the omitted one and keeps the PRIVATE set")
    void replace_attachesNewDetachesOmittedKeepsPrivate() {
        stubSuite(3L);
        final UUID keep = UUID.randomUUID();
        final UUID drop = UUID.randomUUID();
        final UUID add = UUID.randomUUID();
        final UUID owned = UUID.randomUUID();
        final List<MetricSet> attached = List.of(
                set(keep, MetricSetVisibility.PUBLIC),
                set(drop, MetricSetVisibility.PUBLIC),
                set(owned, MetricSetVisibility.PRIVATE));
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(attached);
        when(metricSetRepository.findAllByIds(any()))
                .thenReturn(List.of(set(keep, MetricSetVisibility.PUBLIC), set(add, MetricSetVisibility.PUBLIC)));

        List<UUID> result = service.replaceAttachedPublicSets(SUITE_ID, List.of(keep, add), null);

        verify(metricSetRepository).detach(SUITE_ID, drop);
        verify(metricSetRepository).attach(SUITE_ID, add);
        verify(metricSetRepository, never()).attach(SUITE_ID, keep);
        verify(metricSetRepository, never()).detach(SUITE_ID, owned);
        verify(collisionChecker)
                .assertNoCollisionAcross(
                        eq(SUITE_ID),
                        argThat(ids ->
                                ids.size() == 3 && ids.contains(keep) && ids.contains(add) && ids.contains(owned)));
        verify(suiteProvider).refreshScoreWarnings(SUITE_ID);
        // No If-Match, yet the bump is guarded by the version the replace read (3), so a concurrent change fails it.
        verify(suiteProvider).bumpVersion(SUITE_ID, 3L);
        assertThat(result).containsExactlyInAnyOrder(keep, add, owned);
    }

    @Test
    @DisplayName("A name collision across the resulting sets changes nothing")
    void replace_collision_changesNothing() {
        stubSuite(3L);
        final UUID add = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(List.of());
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of(set(add, MetricSetVisibility.PUBLIC)));
        doThrow(new MetricSetRuleException(MetricSetErrorCode.METRIC_NAME_COLLISION, "clash"))
                .when(collisionChecker)
                .assertNoCollisionAcross(any(), any());

        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, List.of(add), null))
                .isInstanceOf(MetricSetRuleException.class);

        verify(metricSetRepository, never()).attach(any(), any());
        verify(metricSetRepository, never()).detach(any(), any());
    }

    @Test
    @DisplayName("Naming the suite's own PRIVATE set in the list is a no-op")
    void replace_ownPrivateSet_isNoop() {
        stubSuite(3L);
        final UUID owned = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(SUITE_ID))
                .thenReturn(List.of(set(owned, MetricSetVisibility.PRIVATE)));
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of(set(owned, MetricSetVisibility.PRIVATE)));

        List<UUID> result = service.replaceAttachedPublicSets(SUITE_ID, List.of(owned), null);

        verify(metricSetRepository, never()).attach(any(), any());
        verify(metricSetRepository, never()).detach(any(), any());
        verify(suiteProvider, never()).bumpVersion(any(), any());
        assertThat(result).containsExactly(owned);
    }

    @Test
    @DisplayName("A PRIVATE set that belongs to no suite is not attachable")
    void replace_unownedPrivateSet_rejected() {
        stubSuite(3L);
        final UUID orphan = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(List.of());
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of(set(orphan, MetricSetVisibility.PRIVATE)));
        when(metricSetRepository.countDependents(orphan)).thenReturn(0L);

        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, List.of(orphan), null))
                .isInstanceOf(ValidationException.class);

        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("A stale If-Match is a version conflict and nothing is attached or detached")
    void replace_staleIfMatch_conflict() {
        stubSuite(3L);

        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, List.of(UUID.randomUUID()), 2L))
                .isInstanceOf(VersionConflictException.class);

        verify(metricSetRepository, never()).attach(any(), any());
        verify(metricSetRepository, never()).detach(any(), any());
    }

    @Test
    @DisplayName("A matching If-Match guards the suite version bump")
    void replace_matchingIfMatch_guardsBump() {
        stubSuite(3L);
        final UUID add = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(List.of());
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of(set(add, MetricSetVisibility.PUBLIC)));

        service.replaceAttachedPublicSets(SUITE_ID, List.of(add), 3L);

        verify(metricSetRepository).attach(SUITE_ID, add);
        verify(suiteProvider).bumpVersion(SUITE_ID, 3L);
    }

    @Test
    @DisplayName("A PRIVATE set attached to another suite is PRIVATE_METRIC_SET_ALREADY_ATTACHED")
    void replace_privateSetOfAnotherSuite_rejected() {
        stubSuite(3L);
        final UUID foreign = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(List.of());
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of(set(foreign, MetricSetVisibility.PRIVATE)));
        when(metricSetRepository.countDependents(foreign)).thenReturn(1L);

        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, List.of(foreign), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(MetricSetErrorCode.PRIVATE_METRIC_SET_ALREADY_ATTACHED));

        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("An unknown set id is a 404 and nothing is attached")
    void replace_unknownSet_notFound() {
        stubSuite(3L);
        when(metricSetRepository.findAllByIds(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, List.of(UUID.randomUUID()), null))
                .isInstanceOf(EntityNotFoundException.class);

        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("Duplicate ids and more than 20 PUBLIC sets are validation errors")
    void replace_duplicatesAndCap_rejected() {
        final UUID duplicated = UUID.randomUUID();
        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, List.of(duplicated, duplicated), null))
                .isInstanceOf(ValidationException.class);

        final List<UUID> tooMany =
                IntStream.range(0, 21).mapToObj(i -> UUID.randomUUID()).toList();
        stubSuite(3L);
        when(metricSetRepository.findAttachedSets(SUITE_ID)).thenReturn(List.of());
        when(metricSetRepository.findAllByIds(any()))
                .thenReturn(tooMany.stream()
                        .map(id -> set(id, MetricSetVisibility.PUBLIC))
                        .toList());

        assertThatThrownBy(() -> service.replaceAttachedPublicSets(SUITE_ID, tooMany, null))
                .isInstanceOf(ValidationException.class);
        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("An empty list detaches every PUBLIC set but keeps the PRIVATE one")
    void replace_emptyList_detachesAllPublic() {
        stubSuite(3L);
        final UUID pub = UUID.randomUUID();
        final UUID owned = UUID.randomUUID();
        when(metricSetRepository.findAttachedSets(SUITE_ID))
                .thenReturn(List.of(set(pub, MetricSetVisibility.PUBLIC), set(owned, MetricSetVisibility.PRIVATE)));
        when(metricSetRepository.findAllByIds(any()))
                .thenReturn(List.of(set(pub, MetricSetVisibility.PUBLIC), set(owned, MetricSetVisibility.PRIVATE)));

        List<UUID> result = service.replaceAttachedPublicSets(SUITE_ID, List.of(), null);

        verify(metricSetRepository).detach(SUITE_ID, pub);
        verify(metricSetRepository, never()).detach(SUITE_ID, owned);
        assertThat(result).containsExactly(owned);
    }

    // ---------------------------------------------------------------- private set lifecycle

    @Test
    @DisplayName("The first inline add creates a PRIVATE set named after its own id and attaches it")
    void findOrCreatePrivateSet_createsAndAttachesWhenMissing() {
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID)).thenReturn(Optional.empty());
        when(authorResolver.getCreatedBy(null)).thenReturn("author");
        when(metricSetRepository.create(any())).thenAnswer(inv -> inv.getArgument(0));

        MetricSet created = service.findOrCreatePrivateSet(SUITE_ID, null);

        assertThat(created.getVisibility()).isEqualTo(MetricSetVisibility.PRIVATE);
        assertThat(created.getName()).isEqualTo("METRIC_SET_" + created.getId());
        assertThat(created.getCreatedBy()).isEqualTo("author");
        var order = inOrder(suiteProvider, metricSetRepository);
        order.verify(suiteProvider).lockSuite(SUITE_ID);
        order.verify(metricSetRepository).attach(SUITE_ID, created.getId());
        // Implicit (legacy-endpoint) creation keeps the suite ETag valid.
        verify(suiteProvider, never()).bumpVersion(any(), any());
    }

    @Test
    @DisplayName("When a concurrent first add created the private set while this one waited for the lock, it is reused")
    void findOrCreatePrivateSet_concurrentWinner_reused() {
        MetricSet winner = set(SET_ID, MetricSetVisibility.PRIVATE);
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));

        assertThat(service.findOrCreatePrivateSet(SUITE_ID, null)).isSameAs(winner);

        verify(suiteProvider).lockSuite(SUITE_ID);
        verify(metricSetRepository, never()).create(any());
        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("A later inline add reuses the existing private set and creates nothing")
    void findOrCreatePrivateSet_reusesExisting() {
        MetricSet existing = set(SET_ID, MetricSetVisibility.PRIVATE);
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID)).thenReturn(Optional.of(existing));

        assertThat(service.findOrCreatePrivateSet(SUITE_ID, null)).isSameAs(existing);

        verify(suiteProvider, never()).lockSuite(any());
        verify(metricSetRepository, never()).create(any());
        verify(metricSetRepository, never()).attach(any(), any());
    }

    @Test
    @DisplayName("After the private set was published or deleted the lookup finds none and a new one is created")
    void findOrCreatePrivateSet_afterPublish_createsNew() {
        // A published set is PUBLIC, so the suite's private-set lookup comes back empty.
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID)).thenReturn(Optional.empty());
        when(metricSetRepository.create(any())).thenAnswer(inv -> inv.getArgument(0));

        MetricSet created = service.findOrCreatePrivateSet(SUITE_ID, null);

        assertThat(created.getId()).isNotEqualTo(SET_ID);
        verify(metricSetRepository).attach(SUITE_ID, created.getId());
    }

    @Test
    @DisplayName("An emptied PRIVATE set is deleted without another suite refresh or version bump")
    void deletePrivateSetIfEmpty_deletesEmptyPrivateSet() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        when(metricDefinitionRepository.countByMetricSetId(SET_ID)).thenReturn(0L);
        when(metricSetRepository.findDependents(SET_ID)).thenReturn(List.of(dependent("Owner")));

        service.deletePrivateSetIfEmpty(SET_ID);

        verify(metricSetRepository).detach(SUITE_ID, SET_ID);
        verify(metricSetRepository).deleteById(SET_ID);
        verify(suiteProvider, never()).refreshScoreWarnings(any());
        verify(suiteProvider, never()).bumpVersion(any(), any());
    }

    @Test
    @DisplayName("A PRIVATE set that still has metrics, or an emptied PUBLIC set, is kept")
    void deletePrivateSetIfEmpty_keepsNonEmptyAndPublicSets() {
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));
        when(metricDefinitionRepository.countByMetricSetId(SET_ID)).thenReturn(2L);
        service.deletePrivateSetIfEmpty(SET_ID);

        final UUID publicId = UUID.randomUUID();
        when(metricSetRepository.findById(publicId)).thenReturn(Optional.of(set(publicId, MetricSetVisibility.PUBLIC)));
        service.deletePrivateSetIfEmpty(publicId);

        verify(metricSetRepository, never()).deleteById(any());
    }

    @Test
    @DisplayName("Deleting a suite removes its PRIVATE set and leaves PUBLIC sets alone")
    void deletePrivateSetOf_removesOnlyThePrivateSet() {
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID))
                .thenReturn(Optional.of(set(SET_ID, MetricSetVisibility.PRIVATE)));

        service.deletePrivateSetOf(SUITE_ID);

        var order = inOrder(metricSetRepository);
        order.verify(metricSetRepository).detach(SUITE_ID, SET_ID);
        order.verify(metricSetRepository).deleteById(SET_ID);
    }

    @Test
    @DisplayName("A suite without a PRIVATE set deletes nothing")
    void deletePrivateSetOf_noPrivateSet_noop() {
        when(metricSetRepository.findAttachedPrivateSet(SUITE_ID)).thenReturn(Optional.empty());

        service.deletePrivateSetOf(SUITE_ID);

        verify(metricSetRepository, never()).deleteById(any());
    }

    @Test
    @DisplayName("Updating a set's name or description does not touch its dependent suites")
    void update_doesNotTouchDependents() {
        MetricSet existing = set(SET_ID, MetricSetVisibility.PUBLIC);
        when(metricSetRepository.findById(SET_ID)).thenReturn(Optional.of(existing));
        when(metricSetRepository.update(existing)).thenReturn(existing);

        service.update(SET_ID, request(MetricSetVisibility.PUBLIC, null), 0L);

        verify(suiteProvider, never()).refreshScoreWarnings(any());
        verify(metricSetRepository, never()).findDependents(any());
    }

    private void stubSuite(long version) {
        final TestSuite suite = new TestSuite();
        suite.setId(SUITE_ID);
        suite.setVersion(version);
        when(suiteProvider.getSuite(SUITE_ID)).thenReturn(suite);
    }

    private static MetricSetRequestDto request(MetricSetVisibility visibility, UUID suiteId) {
        return MetricSetRequestDto.builder()
                .name("RAG quality")
                .visibility(visibility)
                .bindToSuiteId(suiteId)
                .build();
    }

    private static MetricSet set(UUID id, MetricSetVisibility visibility) {
        return MetricSet.builder()
                .id(id)
                .name("RAG quality")
                .visibility(visibility)
                .version(0L)
                .createdBy("author")
                .build();
    }

    private static MetricSetDependent dependent(String name) {
        return MetricSetDependent.builder().id(SUITE_ID).name(name).build();
    }

    private static DataIntegrityViolationException uniqueViolation() {
        return new DataIntegrityViolationException("duplicate", new SQLException("duplicate key", "23505"));
    }
}
