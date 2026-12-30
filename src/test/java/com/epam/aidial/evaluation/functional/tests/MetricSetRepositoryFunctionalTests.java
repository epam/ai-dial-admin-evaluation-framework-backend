package com.epam.aidial.evaluation.functional.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.functional.helper.MetaTestDataHelper;
import com.epam.aidial.evaluation.functional.helper.MetricDeclarationTestDataProvider;
import com.epam.aidial.evaluation.service.domain.MetricSetService;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DisplayName("Metric Set repository (schema, link table and trigger)")
public abstract class MetricSetRepositoryFunctionalTests extends BaseFunctionalTest {

    private static final UUID ACCURACY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACCURACY_VERSION_ID = UUID.fromString("770e8400-e29b-41d4-a716-446655440001");

    @Autowired
    private MetaTestDataHelper metaTestDataHelper;

    @Autowired
    private MetricDeclarationTestDataProvider metricDeclarationTestDataProvider;

    @Autowired
    private MetricSetRepository metricSetRepository;

    @Autowired
    private TestSuiteMetricDefinitionRepository tsmdRepository;

    @Autowired
    @Qualifier("metaTransactionManager")
    private PlatformTransactionManager metaTransactionManager;

    @Autowired
    private TransactionTimestampContext transactionTimestampContext;

    @Autowired
    private MetricSetService metricSetService;

    @Autowired
    private TestSuiteRepository testSuiteRepository;

    @BeforeEach
    void setUp() {
        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        metricDeclarationTestDataProvider.insertSeedVersionForAccuracy();
        metaTestDataHelper.clearTestSuiteMetricDefinitions();
    }

    @Test
    @DisplayName("Attaching a PRIVATE set to a second suite is rejected with PRIVATE_METRIC_SET_ALREADY_ATTACHED")
    void privateSetAttachedToAnotherSuiteIsRejected() {
        TestSuite suiteA = metaTestDataHelper.createTestSuite("ms-private-a-" + UUID.randomUUID());
        TestSuite suiteB = metaTestDataHelper.createTestSuite("ms-private-b-" + UUID.randomUUID());
        MetricSet privateSet = metaTestDataHelper.findOrCreatePrivateMetricSet(suiteA.getId());

        assertThatThrownBy(() -> metaTestDataHelper.attachMetricSet(suiteB.getId(), privateSet.getId()))
                .hasStackTraceContaining("PRIVATE_METRIC_SET_ALREADY_ATTACHED");

        assertThat(metricSetRepository.countDependents(privateSet.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("A second PRIVATE set on one suite is rejected with SUITE_ALREADY_HAS_PRIVATE_METRIC_SET")
    void secondPrivateSetOnSameSuiteIsRejected() {
        TestSuite suite = metaTestDataHelper.createTestSuite("ms-two-private-" + UUID.randomUUID());
        metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        MetricSet other = metaTestDataHelper.createMetricSet(null, MetricSetVisibility.PRIVATE);

        assertThatThrownBy(() -> metaTestDataHelper.attachMetricSet(suite.getId(), other.getId()))
                .hasStackTraceContaining("SUITE_ALREADY_HAS_PRIVATE_METRIC_SET");

        assertThat(metricSetRepository.findAttachedSets(suite.getId())).hasSize(1);
    }

    @Test
    @DisplayName("Two transactions attaching the same PRIVATE set to two suites: exactly one commits")
    void concurrentAttachOfOnePrivateSetToTwoSuitesCommitsExactlyOne() throws Exception {
        TestSuite suiteA = metaTestDataHelper.createTestSuite("ms-race-a-" + UUID.randomUUID());
        TestSuite suiteB = metaTestDataHelper.createTestSuite("ms-race-b-" + UUID.randomUUID());
        MetricSet privateSet = metaTestDataHelper.createMetricSet(null, MetricSetVisibility.PRIVATE);

        List<RuntimeException> failures = raceAttaches(
                new Attach(suiteA.getId(), privateSet.getId()), new Attach(suiteB.getId(), privateSet.getId()));

        assertThat(failures)
                .singleElement()
                .satisfies(
                        failure -> assertThat(failure).hasStackTraceContaining("PRIVATE_METRIC_SET_ALREADY_ATTACHED"));
        assertThat(metricSetRepository.countDependents(privateSet.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("Two transactions attaching two different PRIVATE sets to one suite: exactly one commits")
    void concurrentAttachOfTwoPrivateSetsToOneSuiteCommitsExactlyOne() throws Exception {
        TestSuite suite = metaTestDataHelper.createTestSuite("ms-race-suite-" + UUID.randomUUID());
        MetricSet first = metaTestDataHelper.createMetricSet(null, MetricSetVisibility.PRIVATE);
        MetricSet second = metaTestDataHelper.createMetricSet(null, MetricSetVisibility.PRIVATE);

        List<RuntimeException> failures =
                raceAttaches(new Attach(suite.getId(), first.getId()), new Attach(suite.getId(), second.getId()));

        assertThat(failures)
                .singleElement()
                .satisfies(
                        failure -> assertThat(failure).hasStackTraceContaining("SUITE_ALREADY_HAS_PRIVATE_METRIC_SET"));
        assertThat(metricSetRepository.findAttachedSets(suite.getId())).hasSize(1);
    }

    @Test
    @DisplayName("A suite can attach several PUBLIC sets next to its PRIVATE set, and PUBLIC sets are shareable")
    void suiteAttachesSeveralPublicSetsAndPublicSetsAreShared() {
        TestSuite suiteA = metaTestDataHelper.createTestSuite("ms-multi-a-" + UUID.randomUUID());
        TestSuite suiteB = metaTestDataHelper.createTestSuite("ms-multi-b-" + UUID.randomUUID());
        MetricSet publicOne =
                metaTestDataHelper.createMetricSet("ms-one-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        MetricSet publicTwo =
                metaTestDataHelper.createMetricSet("ms-two-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        MetricSet privateSet = metaTestDataHelper.findOrCreatePrivateMetricSet(suiteA.getId());

        metaTestDataHelper.attachMetricSet(suiteA.getId(), publicOne.getId());
        metaTestDataHelper.attachMetricSet(suiteA.getId(), publicTwo.getId());
        metaTestDataHelper.attachMetricSet(suiteB.getId(), publicOne.getId());

        assertThat(metricSetRepository.findAttachedSets(suiteA.getId()))
                .extracting(MetricSet::getId)
                .containsExactlyInAnyOrder(publicOne.getId(), publicTwo.getId(), privateSet.getId());
        assertThat(metricSetRepository.findAttachedPrivateSet(suiteA.getId()))
                .get()
                .extracting(MetricSet::getId)
                .isEqualTo(privateSet.getId());
        assertThat(metricSetRepository.findDependents(publicOne.getId()))
                .extracting(d -> d.getId())
                .containsExactlyInAnyOrder(suiteA.getId(), suiteB.getId());
    }

    @Test
    @DisplayName("A suite-scoped metric read returns the union of the metrics of all its attached sets")
    void suiteScopedReadsSpanAttachedSets() {
        TestSuite suiteA = metaTestDataHelper.createTestSuite("ms-union-a-" + UUID.randomUUID());
        TestSuite suiteB = metaTestDataHelper.createTestSuite("ms-union-b-" + UUID.randomUUID());
        MetricSet shared =
                metaTestDataHelper.createMetricSet("ms-shared-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(shared.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Shared");
        metaTestDataHelper.attachMetricSet(suiteA.getId(), shared.getId());
        metaTestDataHelper.attachMetricSet(suiteB.getId(), shared.getId());
        metaTestDataHelper.createTestSuiteMetricDefinition(suiteA.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "OwnToA");

        assertThat(tsmdRepository.findNamesByTestSuiteId(suiteA.getId())).isEqualTo(Set.of("Shared", "OwnToA"));
        assertThat(tsmdRepository.findNamesByTestSuiteId(suiteB.getId())).isEqualTo(Set.of("Shared"));
        assertThat(tsmdRepository.count(suiteA.getId())).isEqualTo(2);
        assertThat(tsmdRepository.findAllAggregatedByTestSuiteId(suiteA.getId()))
                .extracting(m -> m.getName())
                .containsExactlyInAnyOrder("Shared", "OwnToA");
        assertThat(tsmdRepository.findAllEnabledAggregatedByTestSuiteId(suiteB.getId()))
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.getName()).isEqualTo("Shared");
                    assertThat(m.getMetricSetId()).isEqualTo(shared.getId());
                });
        assertThat(tsmdRepository.countByMetricSetId(shared.getId())).isEqualTo(1);
        assertThat(tsmdRepository.findNamesByMetricSetIds(List.of(shared.getId())))
                .isEqualTo(Set.of("Shared"));
    }

    @Test
    @DisplayName("The catalogue list contains only PUBLIC sets")
    void catalogueListContainsOnlyPublicSets() {
        MetricSet publicSet =
                metaTestDataHelper.createMetricSet("ms-list-pub-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        MetricSet privateSet = metaTestDataHelper.createMetricSet(null, MetricSetVisibility.PRIVATE);

        Page<MetricSet> page = metricSetRepository.findAll(
                PageRequest.builder().page(0).size(50).build(), List.of(), true);

        assertThat(page.getContent()).extracting(MetricSet::getId).contains(publicSet.getId());
        assertThat(page.getContent()).extracting(MetricSet::getId).doesNotContain(privateSet.getId());
    }

    @Test
    @DisplayName("PUBLIC set names are unique ignoring case while PRIVATE names may repeat")
    void publicNamesAreUniqueIgnoringCase() {
        final String name = "ms-name-" + UUID.randomUUID();
        metaTestDataHelper.createMetricSet(name, MetricSetVisibility.PUBLIC);

        assertThatThrownBy(() -> metaTestDataHelper.createMetricSet(name.toUpperCase(), MetricSetVisibility.PUBLIC))
                .hasStackTraceContaining("uq_metric_sets_public_name");
        metaTestDataHelper.createMetricSet(name, MetricSetVisibility.PRIVATE);
        metaTestDataHelper.createMetricSet(name, MetricSetVisibility.PRIVATE);

        assertThat(metricSetRepository.existsPublicByNameIgnoreCase(name.toUpperCase()))
                .isTrue();
    }

    @Test
    @DisplayName("A set attached to a suite cannot be deleted")
    void attachedSetCannotBeDeleted() {
        TestSuite suite = metaTestDataHelper.createTestSuite("ms-delete-" + UUID.randomUUID());
        MetricSet publicSet =
                metaTestDataHelper.createMetricSet("ms-del-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.attachMetricSet(suite.getId(), publicSet.getId());

        assertThatThrownBy(() -> metricSetRepository.deleteById(publicSet.getId()))
                .hasStackTraceContaining("fk_tsms_metric_set");

        assertThat(metricSetRepository.existsById(publicSet.getId())).isTrue();
    }

    @Test
    @DisplayName("Deleting a set removes its metric definitions")
    void deletingSetCascadesToMetricDefinitions() {
        MetricSet set =
                metaTestDataHelper.createMetricSet("ms-cascade-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(set.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Doomed");

        metricSetRepository.deleteById(set.getId());

        assertThat(tsmdRepository.countByMetricSetId(set.getId())).isZero();
    }

    @Test
    @DisplayName("Two concurrent first adds to one suite share one private set instead of one failing on the trigger")
    void concurrentFindOrCreatePrivateSetYieldsOneSet() throws Exception {
        TestSuite suite = metaTestDataHelper.createTestSuite("ms-race-create-" + UUID.randomUUID());
        CountDownLatch firstCreated = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<UUID> firstTx = executor.submit(() -> inMetaTransaction(() -> {
                UUID id = metricSetService
                        .findOrCreatePrivateSet(suite.getId(), null)
                        .getId();
                firstCreated.countDown();
                sleepQuietly(500);
                return id;
            }));
            Future<UUID> secondTx = executor.submit(() -> {
                awaitQuietly(firstCreated);
                return inMetaTransaction(() -> metricSetService
                        .findOrCreatePrivateSet(suite.getId(), null)
                        .getId());
            });

            UUID first = firstTx.get(30, TimeUnit.SECONDS);
            UUID second = secondTx.get(30, TimeUnit.SECONDS);

            assertThat(second).isEqualTo(first);
            assertThat(metricSetRepository.findAttachedSets(suite.getId()))
                    .extracting(MetricSet::getId)
                    .containsExactly(first);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("Two concurrent replaces of one suite's PUBLIC sets without If-Match: one commits, the other is a"
            + " version conflict, so colliding sets are never both attached")
    void concurrentReplacesWithoutIfMatchCommitExactlyOne() throws Exception {
        TestSuite suite = metaTestDataHelper.createTestSuite("ms-race-replace-" + UUID.randomUUID());
        MetricSet first =
                metaTestDataHelper.createMetricSet("ms-race-a-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        MetricSet second =
                metaTestDataHelper.createMetricSet("ms-race-b-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(first.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Faithfulness");
        metaTestDataHelper.createMetricDefinitionInSet(
                second.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "faithfulness");
        CountDownLatch firstReplaced = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> firstTx = executor.submit(() -> inMetaTransaction(() -> {
                metricSetService.replaceAttachedPublicSets(suite.getId(), List.of(first.getId()), null);
                firstReplaced.countDown();
                sleepQuietly(500);
            }));
            Future<?> secondTx = executor.submit(() -> {
                awaitQuietly(firstReplaced);
                inMetaTransaction(
                        () -> metricSetService.replaceAttachedPublicSets(suite.getId(), List.of(second.getId()), null));
            });

            firstTx.get(30, TimeUnit.SECONDS);
            assertThatThrownBy(() -> secondTx.get(30, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(VersionConflictException.class);
            assertThat(metricSetRepository.findAttachedSets(suite.getId()))
                    .extracting(MetricSet::getId)
                    .containsExactly(first.getId());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("The write-time name lookup finds suites where another attached set has the name, ignoring case")
    void findSuiteNamesWithMetricNameInOtherSets() {
        TestSuite clashing = metaTestDataHelper.createTestSuite("ms-clash-" + UUID.randomUUID());
        TestSuite clean = metaTestDataHelper.createTestSuite("ms-clean-" + UUID.randomUUID());
        MetricSet edited =
                metaTestDataHelper.createMetricSet("ms-edited-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        MetricSet sibling =
                metaTestDataHelper.createMetricSet("ms-sibling-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(sibling.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Taken");
        metaTestDataHelper.createMetricDefinitionInSet(edited.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Own");
        metaTestDataHelper.attachMetricSet(clashing.getId(), edited.getId());
        metaTestDataHelper.attachMetricSet(clashing.getId(), sibling.getId());
        metaTestDataHelper.attachMetricSet(clean.getId(), edited.getId());

        assertThat(metricSetRepository.findSuiteNamesWithMetricNameInOtherSets(edited.getId(), "TAKEN"))
                .containsExactly(clashing.getName());
        // The set's own metrics are covered by its unique index, not by this lookup.
        assertThat(metricSetRepository.findSuiteNamesWithMetricNameInOtherSets(edited.getId(), "Own"))
                .isEmpty();
        assertThat(metricSetRepository.findSuiteNamesWithMetricNameInOtherSets(edited.getId(), "Free"))
                .isEmpty();
    }

    @Test
    @DisplayName("The binding scan returns only the set's metrics whose config or input bindings contain the fragment")
    void findBindingsContainingMatchesSubstring() {
        MetricSet set = metaTestDataHelper.createMetricSet("ms-scan-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        UUID suiteId = UUID.randomUUID();
        metaTestDataHelper.createMetricDefinitionInSet(
                set.getId(),
                ACCURACY_ID,
                ACCURACY_VERSION_ID,
                "WithSuiteFile",
                "[{\"property\":\"doc\",\"source\":{\"type\":\"Constant\",\"value\":\"@ef/suites/" + suiteId
                        + "/a.pdf\"}}]");
        metaTestDataHelper.createMetricDefinitionInSet(
                set.getId(),
                ACCURACY_ID,
                ACCURACY_VERSION_ID,
                "WithPublicFile",
                "[{\"property\":\"doc\",\"source\":{\"type\":\"Constant\",\"value\":\"public/a.pdf\"}}]");

        assertThat(tsmdRepository.findBindingsContaining(set.getId(), "@ef/suites/"))
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.getName()).isEqualTo("WithSuiteFile");
                    assertThat(m.getInputBindings()).contains(suiteId.toString());
                });
    }

    @Test
    @DisplayName("The suite version bump is unconditional without an expected version and guarded with one")
    void suiteVersionBump() {
        TestSuite suite = metaTestDataHelper.createTestSuite("ms-bump-" + UUID.randomUUID());
        long start = testSuiteRepository.findById(suite.getId()).orElseThrow().getVersion();

        long bumped = inMetaTransaction(() -> testSuiteRepository.bumpVersion(suite.getId(), null, 1L));
        long guarded = inMetaTransaction(() -> testSuiteRepository.bumpVersion(suite.getId(), bumped, 2L));

        assertThat(bumped).isEqualTo(start + 1);
        assertThat(guarded).isEqualTo(start + 2);
        assertThatThrownBy(() -> inMetaTransaction(() -> testSuiteRepository.bumpVersion(suite.getId(), start, 3L)))
                .isInstanceOf(OptimisticLockException.class);
        assertThat(testSuiteRepository.findById(suite.getId()).orElseThrow().getVersion())
                .isEqualTo(start + 2);
    }

    private record Attach(UUID suiteId, UUID setId) {}

    /**
     * Runs the two attaches in two transactions that overlap: the first holds its uncommitted attach for a moment
     * while the second tries to attach, so the second contends on the trigger's row lock. Returns the failures.
     */
    private List<RuntimeException> raceAttaches(Attach first, Attach second) throws Exception {
        CountDownLatch firstAttached = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> firstTx = executor.submit(() -> inMetaTransaction(() -> {
                metricSetRepository.attach(first.suiteId(), first.setId());
                firstAttached.countDown();
                sleepQuietly(500);
            }));
            Future<?> secondTx = executor.submit(() -> {
                awaitQuietly(firstAttached);
                inMetaTransaction(() -> metricSetRepository.attach(second.suiteId(), second.setId()));
            });
            List<RuntimeException> failures = new ArrayList<>();
            for (Future<?> tx : List.of(firstTx, secondTx)) {
                try {
                    tx.get(30, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    failures.add(new IllegalStateException(e.getCause()));
                }
            }
            return failures;
        } finally {
            executor.shutdownNow();
        }
    }

    private void inMetaTransaction(Runnable work) {
        new TransactionTemplate(metaTransactionManager).executeWithoutResult(status -> {
            transactionTimestampContext.initializeIfAbsent();
            work.run();
        });
    }

    private <T> T inMetaTransaction(Supplier<T> work) {
        return new TransactionTemplate(metaTransactionManager).execute(status -> {
            transactionTimestampContext.initializeIfAbsent();
            return work.get();
        });
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
