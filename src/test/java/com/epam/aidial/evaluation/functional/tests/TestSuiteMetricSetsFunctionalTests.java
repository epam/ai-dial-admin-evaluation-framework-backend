package com.epam.aidial.evaluation.functional.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.functional.helper.MetaTestDataHelper;
import com.epam.aidial.evaluation.functional.helper.MetricDeclarationTestDataProvider;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteResponseDto;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningCode;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningDto;
import com.epam.aidial.evaluation.runner.dto.overallscore.WeightedMean;
import com.epam.aidial.evaluation.runner.dto.overallscore.WeightedMetric;
import com.epam.aidial.evaluation.service.domain.MetricSetMetricDefinitionService;
import com.epam.aidial.evaluation.service.domain.MetricSetService;
import com.epam.aidial.evaluation.service.domain.TestSuiteMetricDefinitionService;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetPublishRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricSetsRequestDto;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import com.epam.aidial.evaluation.service.domain.mapper.JsonbMapper;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("Suite metric sets: attachment endpoint and the suite metric-definition alias")
public abstract class TestSuiteMetricSetsFunctionalTests extends BaseFunctionalTest {

    private static final UUID ACCURACY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACCURACY_VERSION_ID = UUID.fromString("770e8400-e29b-41d4-a716-446655440001");

    @Autowired
    private MetaTestDataHelper metaTestDataHelper;

    @Autowired
    private MetricDeclarationTestDataProvider metricDeclarationTestDataProvider;

    @Autowired
    private MetricSetRepository metricSetRepository;

    @Autowired
    private MetricSetService metricSetService;

    @Autowired
    private TestSuiteMetricDefinitionService tsmdService;

    @Autowired
    private MetricSetMetricDefinitionService metricDefinitionService;

    @Autowired
    private JsonbMapper jsonbMapper;

    private TestSuite suite;

    @BeforeEach
    void setUp() {
        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        metricDeclarationTestDataProvider.insertSeedVersionForAccuracy();
        metaTestDataHelper.clearTestSuiteMetricDefinitions();
        suite = metaTestDataHelper.createTestSuite("ms-suite-" + UUID.randomUUID());
    }

    // ---------------------------------------------------------------- attach endpoint

    @Test
    @DisplayName("PUT metric-sets attaches PUBLIC sets next to the PRIVATE set and metricSetIds lists all of them")
    void putAttachesPublicSetsNextToPrivateSet() {
        MetricSet privateSet = createPrivateSetWithMetric("Own");
        MetricSet one = publicSetWithMetric("One");
        MetricSet two = publicSetWithMetric("Two");

        ResponseEntity<TestSuiteResponseDto> response = putMetricSets(List.of(one.getId(), two.getId()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getMetricSetIds())
                .containsExactlyInAnyOrder(one.getId(), two.getId(), privateSet.getId());
        assertThat(getSuite().getMetricSetIds())
                .containsExactlyInAnyOrder(one.getId(), two.getId(), privateSet.getId());
    }

    @Test
    @DisplayName(
            "Replacing with a subset detaches the omitted PUBLIC set, keeps it unchanged and keeps the PRIVATE set")
    void putSubsetDetachesOmittedPublicSetButKeepsPrivateSet() {
        MetricSet privateSet = createPrivateSetWithMetric("Own");
        MetricSet keep = publicSetWithMetric("Keep");
        MetricSet drop = publicSetWithMetric("Drop");
        putMetricSets(List.of(keep.getId(), drop.getId()));

        ResponseEntity<TestSuiteResponseDto> response = putMetricSets(List.of(keep.getId()));

        assertThat(response.getBody().getMetricSetIds()).containsExactlyInAnyOrder(keep.getId(), privateSet.getId());
        assertThat(metricSetRepository.findById(drop.getId())).isPresent();
        assertThat(metricSetRepository.findDependents(drop.getId())).isEmpty();
    }

    @Test
    @DisplayName("Repeating the same replace is idempotent")
    void putIsIdempotent() {
        MetricSet one = publicSetWithMetric("One");

        putMetricSets(List.of(one.getId()));
        ResponseEntity<TestSuiteResponseDto> second = putMetricSets(List.of(one.getId()));

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().getMetricSetIds()).containsExactly(one.getId());
    }

    @Test
    @DisplayName("An empty list detaches every PUBLIC set")
    void putEmptyListDetachesAllPublicSets() {
        MetricSet one = publicSetWithMetric("One");
        putMetricSets(List.of(one.getId()));

        ResponseEntity<TestSuiteResponseDto> response = putMetricSets(List.of());

        assertThat(response.getBody().getMetricSetIds()).isEmpty();
    }

    @Test
    @DisplayName("An unknown Metric Set or an unknown suite is a 404")
    void putUnknownSetOrSuiteIsNotFound() {
        assertThat(putMetricSets(List.of(UUID.randomUUID())).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> unknownSuite = restTemplate.exchange(
                apiUrl("/test-suites/" + UUID.randomUUID() + "/metric-sets"),
                HttpMethod.PUT,
                jsonEntity(TestSuiteMetricSetsRequestDto.builder()
                        .metricSetIds(List.of())
                        .build()),
                String.class);
        assertThat(unknownSuite.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("Duplicate ids, a null id and more than 20 PUBLIC sets are rejected with 400")
    void putInvalidListsAreBadRequests() {
        MetricSet one = publicSetWithMetric("One");
        assertThat(putMetricSets(List.of(one.getId(), one.getId())).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(putMetricSets(Arrays.asList(one.getId(), null)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        List<UUID> twentyOne = IntStream.range(0, 21)
                .mapToObj(i -> metaTestDataHelper
                        .createMetricSet("cap-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC)
                        .getId())
                .toList();
        assertThat(putMetricSets(twentyOne).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(getSuite().getMetricSetIds()).isEmpty();
    }

    @Test
    @DisplayName("A replace that changes the attachments bumps the suite version and ETag; a no-op replace does not")
    void putBumpsSuiteVersionOnlyWhenAttachmentsChange() {
        MetricSet one = publicSetWithMetric("One");
        final long before = getSuite().getVersion();

        ResponseEntity<TestSuiteResponseDto> changed = putMetricSets(List.of(one.getId()));
        ResponseEntity<TestSuiteResponseDto> unchanged = putMetricSets(List.of(one.getId()));

        assertThat(changed.getBody().getVersion()).isEqualTo(before + 1);
        assertThat(changed.getHeaders().getETag()).isEqualTo("\"" + (before + 1) + "\"");
        assertThat(unchanged.getBody().getVersion()).isEqualTo(before + 1);
    }

    @Test
    @DisplayName("A replace with a stale If-Match is 409 VERSION_CONFLICT and leaves the attachments unchanged")
    void putWithStaleIfMatchIsConflict() {
        MetricSet one = publicSetWithMetric("One");
        final long version = getSuite().getVersion();

        ResponseEntity<String> stale = putMetricSets(List.of(one.getId()), "\"" + (version + 5) + "\"", String.class);
        ResponseEntity<TestSuiteResponseDto> current =
                putMetricSets(List.of(one.getId()), "\"" + version + "\"", TestSuiteResponseDto.class);

        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stale.getBody()).contains("VERSION_CONFLICT");
        assertThat(current.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(current.getBody().getMetricSetIds()).containsExactly(one.getId());
        assertThat(current.getBody().getVersion()).isEqualTo(version + 1);
    }

    @Test
    @DisplayName(
            "Adding a metric through the legacy suite endpoint does not change the suite version (ETag stays valid)")
    void aliasAddKeepsSuiteVersion() {
        final long before = getSuite().getVersion();

        addMetric("Own");

        assertThat(metricSetRepository.findAttachedPrivateSet(suite.getId())).isPresent();
        assertThat(getSuite().getVersion()).isEqualTo(before);
    }

    // ---------------------------------------------------------------- alias

    @Test
    @DisplayName("The first add through the alias creates the suite's private set; the second add reuses it")
    void aliasFirstAddCreatesPrivateSetSecondAddReusesIt() {
        TestSuiteMetricDefinitionResponseDto first = addMetric("First");
        assertThat(getSuite().getMetricSetIds()).containsExactly(first.getMetricSetId());
        MetricSet created = metricSetRepository.findById(first.getMetricSetId()).orElseThrow();
        assertThat(created.getVisibility()).isEqualTo(MetricSetVisibility.PRIVATE);
        assertThat(created.getName()).isEqualTo("METRIC_SET_" + created.getId());

        TestSuiteMetricDefinitionResponseDto second = addMetric("Second");

        assertThat(second.getMetricSetId()).isEqualTo(first.getMetricSetId());
        assertThat(metricSetRepository.findAttachedSets(suite.getId())).hasSize(1);
    }

    @Test
    @DisplayName("An add with only a PUBLIC set attached creates a private set and leaves the PUBLIC set unchanged")
    void aliasAddWithOnlyPublicSetAttachedCreatesPrivateSet() {
        MetricSet shared = publicSetWithMetric("Shared");
        putMetricSets(List.of(shared.getId()));
        long versionBefore =
                metricSetRepository.findById(shared.getId()).orElseThrow().getVersion();

        TestSuiteMetricDefinitionResponseDto added = addMetric("Own");

        assertThat(added.getMetricSetId()).isNotEqualTo(shared.getId());
        assertThat(metricSetRepository
                        .findById(added.getMetricSetId())
                        .orElseThrow()
                        .getVisibility())
                .isEqualTo(MetricSetVisibility.PRIVATE);
        assertThat(getSuite().getMetricSetIds()).containsExactlyInAnyOrder(shared.getId(), added.getMetricSetId());
        assertThat(metricSetRepository.findById(shared.getId()).orElseThrow().getVersion())
                .isEqualTo(versionBefore);
    }

    @Test
    @DisplayName("After the private set was published, the next add creates a new private set")
    void aliasAddAfterPublishCreatesNewPrivateSet() {
        TestSuiteMetricDefinitionResponseDto first = addMetric("First");
        metricSetService.publish(
                first.getMetricSetId(),
                MetricSetPublishRequestDto.builder()
                        .name("published-" + UUID.randomUUID())
                        .build());

        TestSuiteMetricDefinitionResponseDto next = addMetric("Next");

        assertThat(next.getMetricSetId()).isNotEqualTo(first.getMetricSetId());
        assertThat(metricSetRepository
                        .findById(first.getMetricSetId())
                        .orElseThrow()
                        .getVisibility())
                .isEqualTo(MetricSetVisibility.PUBLIC);
        assertThat(getSuite().getMetricSetIds())
                .containsExactlyInAnyOrder(first.getMetricSetId(), next.getMetricSetId());
    }

    @Test
    @DisplayName("Alias reads return the union of the attached sets, each metric carrying its metricSetId")
    void aliasReadReturnsUnionWithMetricSetIds() {
        MetricSet shared = publicSetWithMetric("Shared");
        putMetricSets(List.of(shared.getId()));
        TestSuiteMetricDefinitionResponseDto own = addMetric("Own");

        List<TestSuiteMetricDefinitionResponseDto> metrics = listMetrics();

        assertThat(metrics)
                .extracting(TestSuiteMetricDefinitionResponseDto::getName)
                .containsExactlyInAnyOrder("Shared", "Own");
        assertThat(metrics)
                .filteredOn(m -> "Shared".equals(m.getName()))
                .singleElement()
                .extracting(TestSuiteMetricDefinitionResponseDto::getMetricSetId)
                .isEqualTo(shared.getId());
        assertThat(metrics)
                .filteredOn(m -> "Own".equals(m.getName()))
                .singleElement()
                .extracting(TestSuiteMetricDefinitionResponseDto::getMetricSetId)
                .isEqualTo(own.getMetricSetId());
    }

    @Test
    @DisplayName("Deleting the last metric of the private set deletes the set; the next add creates a fresh one")
    void aliasDeleteLastMetricRemovesPrivateSet() {
        TestSuiteMetricDefinitionResponseDto only = addMetric("Only");

        restTemplate.delete(apiUrl("/test-suites/" + suite.getId() + "/metric-definitions/" + only.getId()));

        assertThat(metricSetRepository.existsById(only.getMetricSetId())).isFalse();
        assertThat(getSuite().getMetricSetIds()).isEmpty();
        TestSuiteMetricDefinitionResponseDto again = addMetric("Again");
        assertThat(again.getMetricSetId()).isNotEqualTo(only.getMetricSetId());
    }

    @Test
    @DisplayName("Deleting one of several metrics keeps the private set")
    void aliasDeleteNonLastMetricKeepsPrivateSet() {
        TestSuiteMetricDefinitionResponseDto first = addMetric("First");
        addMetric("Second");

        restTemplate.delete(apiUrl("/test-suites/" + suite.getId() + "/metric-definitions/" + first.getId()));

        assertThat(metricSetRepository.existsById(first.getMetricSetId())).isTrue();
    }

    @Test
    @DisplayName("Editing a shared metric through the alias updates the shared set and bumps its version")
    void aliasEditOfSharedMetricBumpsSetVersion() {
        MetricSet shared = publicSetWithMetric("Shared");
        putMetricSets(List.of(shared.getId()));
        long versionBefore =
                metricSetRepository.findById(shared.getId()).orElseThrow().getVersion();
        UUID metricId = findMetricIdByName("Shared");

        ResponseEntity<TestSuiteMetricDefinitionResponseDto> updated = restTemplate.exchange(
                apiUrl("/test-suites/" + suite.getId() + "/metric-definitions/" + metricId),
                HttpMethod.PUT,
                jsonEntity(TestSuiteMetricDefinitionRequestDto.builder()
                        .name("Shared")
                        .metricDeclarationId(ACCURACY_ID)
                        .metricDeclarationVersionId(ACCURACY_VERSION_ID)
                        .enabled(false)
                        .configBindings(List.of())
                        .inputBindings(List.of())
                        .build()),
                TestSuiteMetricDefinitionResponseDto.class);

        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().getMetricSetId()).isEqualTo(shared.getId());
        assertThat(updated.getBody().isEnabled()).isFalse();
        assertThat(metricSetRepository.findById(shared.getId()).orElseThrow().getVersion())
                .isGreaterThan(versionBefore);
    }

    // ---------------------------------------------------------------- score references, guards, collisions

    @Test
    @DisplayName("Score references resolve across attached sets, and detaching a set leaves a dangling reference")
    void scoreReferencesResolveOverTheUnionOfAttachedSets() {
        MetricSet first = publicSetWithMetric("MetricA");
        MetricSet second = publicSetWithMetric("MetricB");
        metaTestDataHelper.setOverallScore(
                suite.getId(),
                jsonbMapper.mapOverallScore(new WeightedMean(List.of(
                        new WeightedMetric("MetricA", "score", BigDecimal.ONE),
                        new WeightedMetric("MetricB", "score", BigDecimal.ONE)))));

        TestSuiteResponseDto attachedBoth =
                putMetricSets(List.of(first.getId(), second.getId())).getBody();
        assertThat(scoreWarnings(attachedBoth)).isEmpty();
        assertThat(attachedBoth.isValid()).isTrue();

        TestSuiteResponseDto detached = putMetricSets(List.of(first.getId())).getBody();
        assertThat(scoreWarnings(detached)).singleElement().satisfies(w -> {
            assertThat(w.getCode()).isEqualTo(ValidationWarningCode.UNRESOLVED_REFERENCE);
            assertThat(w.getFieldName()).isEqualTo("MetricB");
        });
        assertThat(detached.isValid()).isFalse();
    }

    @Test
    @DisplayName(
            "Deleting a metric of a PUBLIC set that a dependent suite's score references is refused and changes nothing")
    void deletingReferencedSharedMetricIsRefused() {
        MetricSet shared = publicSetWithMetric("Referenced");
        putMetricSets(List.of(shared.getId()));
        metaTestDataHelper.setOverallScore(
                suite.getId(),
                jsonbMapper.mapOverallScore(
                        new WeightedMean(List.of(new WeightedMetric("Referenced", "score", BigDecimal.ONE)))));
        UUID metricId = findMetricIdByName("Referenced");

        assertThatThrownBy(() -> metricDefinitionService.delete(shared.getId(), metricId, null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_SET_METRIC_IN_USE));

        assertThat(listMetrics())
                .extracting(TestSuiteMetricDefinitionResponseDto::getName)
                .contains("Referenced");
    }

    @Test
    @DisplayName(
            "Attaching sets with the same metric name, ignoring case, is a collision and the attachment is unchanged")
    void attachingSetsWithCollidingNamesIsRefused() {
        MetricSet first = publicSetWithMetric("Faithfulness");
        MetricSet second = publicSetWithMetric("faithfulness");

        assertThatThrownBy(() -> metricSetService.replaceAttachedPublicSets(
                        suite.getId(), List.of(first.getId(), second.getId()), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION));

        assertThat(metricSetRepository.findAttachedSets(suite.getId())).isEmpty();
    }

    @Test
    @DisplayName("An alias add whose name collides with an attached set creates neither the metric nor a private set")
    void aliasAddCollisionCreatesNothing() {
        MetricSet shared = publicSetWithMetric("Faithfulness");
        putMetricSets(List.of(shared.getId()));

        assertThatThrownBy(() -> tsmdService.create(suite.getId(), request("faithfulness"), null))
                .isInstanceOfSatisfying(
                        MetricSetRuleException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MetricSetErrorCode.METRIC_NAME_COLLISION));

        assertThat(metricSetRepository.findAttachedSets(suite.getId()))
                .extracting(MetricSet::getId)
                .containsExactly(shared.getId());
        assertThat(metricSetRepository.findAttachedPrivateSet(suite.getId())).isEmpty();
    }

    @Test
    @DisplayName("Renaming an unreferenced metric of a shared set refreshes the score warnings of its suites")
    void sharedRenameRefreshesDependentSuites() {
        MetricSet shared = publicSetWithMetric("Old");
        putMetricSets(List.of(shared.getId()));
        metaTestDataHelper.setOverallScore(
                suite.getId(),
                jsonbMapper.mapOverallScore(
                        new WeightedMean(List.of(new WeightedMetric("New", "score", BigDecimal.ONE)))));
        assertThat(scoreWarnings(getSuite())).isNotEmpty();
        UUID metricId = findMetricIdByName("Old");

        metricDefinitionService.update(shared.getId(), metricId, request("New"), null);

        assertThat(scoreWarnings(getSuite())).isEmpty();
    }

    // ---------------------------------------------------------------- per-suite context validation

    @Test
    @DisplayName("The same shared metric is valid for the suite that declares the response column and unresolved for"
            + " the one that does not; suite validity is unaffected and only the valid one runs the metric")
    void sameSharedMetricHasDifferentValidityPerSuite() {
        TestSuite declares = metaTestDataHelper.createTestSuiteWithResponseColumns(
                "ctx-declares-" + UUID.randomUUID(), "[{\"name\":\"answer\",\"type\":\"STRING\"}]");
        TestSuite lacks = metaTestDataHelper.createTestSuiteWithResponseColumns("ctx-lacks-" + UUID.randomUUID(), "[]");
        MetricSet shared = metaTestDataHelper.createMetricSet("ctx-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(
                shared.getId(),
                ACCURACY_ID,
                ACCURACY_VERSION_ID,
                "UsesAnswer",
                "[{\"property\":\"actual\",\"source\":{\"$type\":\"Response\",\"columnName\":\"answer\"}}]");
        metaTestDataHelper.attachMetricSet(declares.getId(), shared.getId());
        metaTestDataHelper.attachMetricSet(lacks.getId(), shared.getId());

        assertThat(metricsOf(declares)).singleElement().satisfies(m -> {
            assertThat(m.isValid()).isTrue();
            assertThat(m.getValidationWarnings()).isEmpty();
        });
        assertThat(metricsOf(lacks)).singleElement().satisfies(m -> {
            assertThat(m.isValid()).isFalse();
            assertThat(m.getValidationWarnings()).isNotEmpty();
        });
        assertThat(metricSetRepository.findById(shared.getId())).isPresent();
        assertThat(tsmdService.findAllEnabledAndValidAggregatedByTestSuiteId(declares.getId()))
                .extracting(m -> m.getName())
                .containsExactly("UsesAnswer");
        assertThat(tsmdService.findAllEnabledAndValidAggregatedByTestSuiteId(lacks.getId()))
                .isEmpty();
        assertThat(restTemplate
                        .getForEntity(apiUrl("/test-suites/" + lacks.getId()), TestSuiteResponseDto.class)
                        .getBody()
                        .isValid())
                .isTrue();
    }

    @Test
    @DisplayName("A metric stored invalid before metric sets (stale suite-context verdict) runs once it is valid for"
            + " the suite, matching what the suite's metric list and the set-scoped read report")
    void legacyStoredInvalidMetricRunsWhenValidInSuiteContext() {
        TestSuite fixed = metaTestDataHelper.createTestSuiteWithResponseColumns(
                "legacy-" + UUID.randomUUID(), "[{\"name\":\"answer\",\"type\":\"STRING\"}]");
        UUID metricId = metaTestDataHelper
                .createMetricDefinitionInSet(
                        metaTestDataHelper
                                .findOrCreatePrivateMetricSet(fixed.getId())
                                .getId(),
                        ACCURACY_ID,
                        ACCURACY_VERSION_ID,
                        "UsesAnswer",
                        "[{\"property\":\"actual\",\"source\":{\"$type\":\"Response\",\"columnName\":\"answer\"}}]")
                .getId();
        // As migrated: the old revalidation had stored "unresolved column" before the suite gained the column.
        metaTestDataHelper.forceTsmdInvalid(
                metricId,
                "[{\"code\":\"UNRESOLVED_REFERENCE\",\"message\":\"Column 'answer' not found\","
                        + "\"path\":\"$.inputBindings\"}]");

        assertThat(metricsOf(fixed))
                .singleElement()
                .satisfies(m -> assertThat(m.isValid()).isTrue());
        assertThat(tsmdService.findAllEnabledAndValidAggregatedByTestSuiteId(fixed.getId()))
                .extracting(m -> m.getName())
                .containsExactly("UsesAnswer");
        UUID setId = metricSetRepository
                .findAttachedPrivateSet(fixed.getId())
                .orElseThrow()
                .getId();
        TestSuiteMetricDefinitionResponseDto setScoped = restTemplate
                .getForEntity(
                        apiUrl("/metric-sets/" + setId + "/metric-definitions/" + metricId),
                        TestSuiteMetricDefinitionResponseDto.class)
                .getBody();
        assertThat(setScoped.isValid()).isTrue();
        assertThat(setScoped.getValidationWarnings()).isEmpty();
    }

    @Test
    @DisplayName("The run read returns the enabled and valid metrics of every attached set, PUBLIC and PRIVATE")
    void runReadSpansAllAttachedSets() {
        MetricSet one = publicSetWithMetric("FromOne");
        MetricSet two = publicSetWithMetric("FromTwo");
        createPrivateSetWithMetric("FromPrivate");
        putMetricSets(List.of(one.getId(), two.getId()));
        UUID disabledId = metaTestDataHelper
                .createMetricDefinitionInSet(one.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Disabled")
                .getId();
        metaTestDataHelper.setMetricEnabled(disabledId, false);

        assertThat(tsmdService.findAllEnabledAndValidAggregatedByTestSuiteId(suite.getId()))
                .extracting(m -> m.getName())
                .containsExactlyInAnyOrder("FromOne", "FromTwo", "FromPrivate");
    }

    // ---------------------------------------------------------------- suite delete

    @Test
    @DisplayName("Deleting a suite removes its private set and metrics and leaves attached PUBLIC sets untouched")
    void deletingSuiteRemovesPrivateSetKeepsPublicSets() {
        MetricSet shared = publicSetWithMetric("Shared");
        putMetricSets(List.of(shared.getId()));
        TestSuiteMetricDefinitionResponseDto own = addMetric("Own");

        ResponseEntity<String> deleted =
                restTemplate.exchange(apiUrl("/test-suites/" + suite.getId()), HttpMethod.DELETE, null, String.class);

        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(metricSetRepository.existsById(own.getMetricSetId())).isFalse();
        assertThat(metricSetRepository.existsById(shared.getId())).isTrue();
        assertThat(metricSetRepository.findDependents(shared.getId())).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private static List<ValidationWarningDto> scoreWarnings(TestSuiteResponseDto dto) {
        return dto.getValidationWarnings().stream()
                .filter(w -> w.getPath() != null && w.getPath().startsWith("$.overallScore."))
                .toList();
    }

    private ResponseEntity<TestSuiteResponseDto> putMetricSets(List<UUID> ids) {
        return restTemplate.exchange(
                apiUrl("/test-suites/" + suite.getId() + "/metric-sets"),
                HttpMethod.PUT,
                jsonEntity(TestSuiteMetricSetsRequestDto.builder()
                        .metricSetIds(ids)
                        .build()),
                TestSuiteResponseDto.class);
    }

    private <T> ResponseEntity<T> putMetricSets(List<UUID> ids, String ifMatch, Class<T> type) {
        final HttpEntity<TestSuiteMetricSetsRequestDto> base = jsonEntity(
                TestSuiteMetricSetsRequestDto.builder().metricSetIds(ids).build());
        final HttpHeaders headers = new HttpHeaders();
        headers.putAll(base.getHeaders());
        headers.set(HttpHeaders.IF_MATCH, ifMatch);
        return restTemplate.exchange(
                apiUrl("/test-suites/" + suite.getId() + "/metric-sets"),
                HttpMethod.PUT,
                new HttpEntity<>(base.getBody(), headers),
                type);
    }

    private TestSuiteResponseDto getSuite() {
        return restTemplate
                .getForEntity(apiUrl("/test-suites/" + suite.getId()), TestSuiteResponseDto.class)
                .getBody();
    }

    private TestSuiteMetricDefinitionResponseDto addMetric(String name) {
        ResponseEntity<TestSuiteMetricDefinitionResponseDto> response = restTemplate.postForEntity(
                apiUrl("/test-suites/" + suite.getId() + "/metric-definitions"),
                jsonEntity(request(name)),
                TestSuiteMetricDefinitionResponseDto.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    private UUID findMetricIdByName(String name) {
        return listMetrics().stream()
                .filter(m -> name.equals(m.getName()))
                .findFirst()
                .orElseThrow()
                .getId();
    }

    private List<TestSuiteMetricDefinitionResponseDto> listMetrics() {
        return metricsOf(suite);
    }

    private List<TestSuiteMetricDefinitionResponseDto> metricsOf(TestSuite target) {
        ResponseEntity<PageResponseDto<TestSuiteMetricDefinitionResponseDto>> response = restTemplate.exchange(
                apiUrl("/test-suites/" + target.getId() + "/metric-definitions?size=50"),
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {});
        return response.getBody().getContent();
    }

    private MetricSet createPrivateSetWithMetric(String metricName) {
        MetricSet set = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        metaTestDataHelper.createMetricDefinitionInSet(set.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, metricName);
        return set;
    }

    private MetricSet publicSetWithMetric(String metricName) {
        MetricSet set = metaTestDataHelper.createMetricSet("pub-" + UUID.randomUUID(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(set.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, metricName);
        return set;
    }

    private static TestSuiteMetricDefinitionRequestDto request(String name) {
        return TestSuiteMetricDefinitionRequestDto.builder()
                .name(name)
                .metricDeclarationId(ACCURACY_ID)
                .metricDeclarationVersionId(ACCURACY_VERSION_ID)
                .enabled(true)
                .configBindings(List.of())
                .inputBindings(List.of())
                .build();
    }
}
