package com.epam.aidial.evaluation.functional.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.functional.helper.MetaTestDataHelper;
import com.epam.aidial.evaluation.functional.helper.MetricDeclarationTestDataProvider;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.ConstantBindingSourceDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricParameterBindingDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetCloneRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetDependentSuiteDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetPublishRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteMetricDefinitionResponseDto;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

@DisplayName("Metric sets: REST endpoints, set-scoped metric definitions, clone and detach")
public abstract class MetricSetApiFunctionalTests extends BaseFunctionalTest {

    private static final UUID ACCURACY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACCURACY_VERSION_ID = UUID.fromString("770e8400-e29b-41d4-a716-446655440001");

    @Autowired
    private MetaTestDataHelper metaTestDataHelper;

    @Autowired
    private MetricDeclarationTestDataProvider metricDeclarationTestDataProvider;

    @Autowired
    private MetricSetRepository metricSetRepository;

    @Autowired
    private TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    private TestSuite suite;

    @BeforeEach
    void setUp() {
        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        metricDeclarationTestDataProvider.insertSeedVersionForAccuracy();
        metaTestDataHelper.clearTestSuiteMetricDefinitions();
        suite = metaTestDataHelper.createTestSuite("api-suite-" + UUID.randomUUID());
    }

    // ---------------------------------------------------------------- create

    @Test
    @DisplayName("POST creates a PUBLIC set with version 0 and an ETag")
    void createPublicSet() {
        ResponseEntity<MetricSetResponseDto> response = restTemplate.postForEntity(
                apiUrl("/metric-sets"), jsonEntity(publicRequest(uniqueName())), MetricSetResponseDto.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().getVersion()).isZero();
        assertThat(response.getBody().getVisibility()).isEqualTo(MetricSetVisibility.PUBLIC);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"0\"");
    }

    @Test
    @DisplayName("POST PRIVATE without bindToSuiteId and PUBLIC with it are 400 with their own codes")
    void createVisibilityBindingMismatches() {
        assertThat(post(
                        "/metric-sets",
                        MetricSetRequestDto.builder()
                                .name(uniqueName())
                                .visibility(MetricSetVisibility.PRIVATE)
                                .build()))
                .satisfies(r -> {
                    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(r.getBody()).containsEntry("code", "PRIVATE_METRIC_SET_REQUIRES_SUITE_BINDING");
                });
        assertThat(post(
                        "/metric-sets",
                        MetricSetRequestDto.builder()
                                .name(uniqueName())
                                .visibility(MetricSetVisibility.PUBLIC)
                                .bindToSuiteId(suite.getId())
                                .build()))
                .satisfies(r -> {
                    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(r.getBody()).containsEntry("code", "PUBLIC_METRIC_SET_FORBIDS_SUITE_BINDING");
                });
    }

    @Test
    @DisplayName("POST PRIVATE with bindToSuiteId attaches it; a second PRIVATE set for the suite is 409")
    void createPrivateSetAttachesAndSecondIsRejected() {
        MetricSetRequestDto request = MetricSetRequestDto.builder()
                .name(uniqueName())
                .visibility(MetricSetVisibility.PRIVATE)
                .bindToSuiteId(suite.getId())
                .build();

        ResponseEntity<Map<String, Object>> first = post("/metric-sets", request);
        ResponseEntity<Map<String, Object>> second = post("/metric-sets", request);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(metricSetRepository.findAttachedPrivateSet(suite.getId())).isPresent();
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(second.getBody()).containsEntry("code", "SUITE_ALREADY_HAS_PRIVATE_METRIC_SET");
    }

    @Test
    @DisplayName("A duplicate PUBLIC name (ignoring case) is 409 UNIQUE_CONSTRAINT_VIOLATION")
    void createDuplicatePublicName() {
        String name = uniqueName();
        post("/metric-sets", publicRequest(name));

        ResponseEntity<Map<String, Object>> duplicate = post("/metric-sets", publicRequest(name.toUpperCase()));

        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("code", "UNIQUE_CONSTRAINT_VIOLATION");
    }

    // ---------------------------------------------------------------- list / get / update / delete

    @Test
    @DisplayName("List returns only PUBLIC sets, GET by id also returns PRIVATE ones, and a visibility filter is 400")
    void listIsPublicOnly() {
        MetricSet publicSet = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        MetricSet privateSet = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());

        ResponseEntity<PageResponseDto<MetricSetResponseDto>> list = restTemplate.exchange(
                apiUrl("/metric-sets?size=100"),
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<PageResponseDto<MetricSetResponseDto>>() {});

        assertThat(list.getBody().getContent())
                .extracting(MetricSetResponseDto::getId)
                .contains(publicSet.getId())
                .doesNotContain(privateSet.getId());
        assertThat(restTemplate
                        .getForEntity(apiUrl("/metric-sets/" + privateSet.getId()), MetricSetResponseDto.class)
                        .getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(restTemplate
                        .getForEntity(apiUrl("/metric-sets?filter=visibility:eq:PRIVATE"), String.class)
                        .getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(restTemplate
                        .getForEntity(apiUrl("/metric-sets/" + UUID.randomUUID()), String.class)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("PUT needs If-Match: matching version bumps it, stale is 409 VERSION_CONFLICT, missing is 400")
    void updateWithIfMatch() {
        MetricSet set = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        String renamed = uniqueName();

        ResponseEntity<MetricSetResponseDto> ok =
                put("/metric-sets/" + set.getId(), "\"0\"", publicRequest(renamed), MetricSetResponseDto.class);
        ResponseEntity<Map<String, Object>> stale = put(
                "/metric-sets/" + set.getId(),
                "\"0\"",
                publicRequest(uniqueName()),
                new ParameterizedTypeReference<>() {});
        ResponseEntity<String> missing = restTemplate.exchange(
                apiUrl("/metric-sets/" + set.getId()),
                HttpMethod.PUT,
                jsonEntity(publicRequest(uniqueName())),
                String.class);

        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ok.getBody().getName()).isEqualTo(renamed);
        assertThat(ok.getBody().getVersion()).isEqualTo(1L);
        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stale.getBody()).containsEntry("code", "VERSION_CONFLICT");
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("DELETE: an unattached set is 204 with its metrics, an attached PUBLIC set is 409 INVALID_OPERATION")
    void delete() {
        MetricSet free = publicSetWithMetric("Free");
        MetricSet attached = publicSetWithMetric("Attached");
        metaTestDataHelper.attachMetricSet(suite.getId(), attached.getId());

        ResponseEntity<Void> deleted =
                restTemplate.exchange(apiUrl("/metric-sets/" + free.getId()), HttpMethod.DELETE, null, Void.class);
        ResponseEntity<Map<String, Object>> rejected = restTemplate.exchange(
                apiUrl("/metric-sets/" + attached.getId()),
                HttpMethod.DELETE,
                null,
                new ParameterizedTypeReference<>() {});

        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(metricSetRepository.findById(free.getId())).isEmpty();
        assertThat(metricDefinitionRepository.countByMetricSetId(free.getId())).isZero();
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejected.getBody()).containsEntry("code", "INVALID_OPERATION");
    }

    @Test
    @DisplayName("GET /{id}/test-suites lists the attached suites with id, name and description")
    void dependents() {
        MetricSet set = publicSetWithMetric("M");
        metaTestDataHelper.attachMetricSet(suite.getId(), set.getId());

        ResponseEntity<MetricSetDependentSuiteDto[]> response = restTemplate.getForEntity(
                apiUrl("/metric-sets/" + set.getId() + "/test-suites"), MetricSetDependentSuiteDto[].class);

        assertThat(response.getBody())
                .singleElement()
                .satisfies(dependent -> assertThat(dependent.getId()).isEqualTo(suite.getId()));
    }

    // ---------------------------------------------------------------- publish

    @Test
    @DisplayName("POST publish makes a PRIVATE set PUBLIC under the given name")
    void publish() {
        MetricSet privateSet = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        String name = uniqueName();

        ResponseEntity<MetricSetResponseDto> response = restTemplate.postForEntity(
                apiUrl("/metric-sets/" + privateSet.getId() + "/publish"),
                jsonEntity(MetricSetPublishRequestDto.builder().name(name).build()),
                MetricSetResponseDto.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getName()).isEqualTo(name);
        assertThat(response.getBody().getVisibility()).isEqualTo(MetricSetVisibility.PUBLIC);
    }

    // ---------------------------------------------------------------- set-scoped metric definitions

    @Test
    @DisplayName("Set-scoped metric CRUD works; every write returns the bumped set version as ETag")
    void setScopedMetricDefinitions() {
        MetricSet set = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.attachMetricSet(suite.getId(), set.getId());
        String base = "/metric-sets/" + set.getId() + "/metric-definitions";

        ResponseEntity<TestSuiteMetricDefinitionResponseDto> created = restTemplate.postForEntity(
                apiUrl(base), jsonEntity(metric("Own")), TestSuiteMetricDefinitionResponseDto.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getHeaders().getETag()).isEqualTo("\"1\"");
        UUID metricId = created.getBody().getId();
        assertThat(created.getBody().getMetricSetId()).isEqualTo(set.getId());

        assertThat(restTemplate
                        .getForEntity(apiUrl(base + "/" + metricId), TestSuiteMetricDefinitionResponseDto.class)
                        .getBody()
                        .getName())
                .isEqualTo("Own");
        ResponseEntity<TestSuiteMetricDefinitionResponseDto> updated = restTemplate.exchange(
                apiUrl(base + "/" + metricId),
                HttpMethod.PUT,
                jsonEntity(metric("Renamed")),
                TestSuiteMetricDefinitionResponseDto.class);
        assertThat(updated.getBody().getName()).isEqualTo("Renamed");
        assertThat(updated.getHeaders().getETag()).isEqualTo("\"2\"");
        ResponseEntity<Void> deleted =
                restTemplate.exchange(apiUrl(base + "/" + metricId), HttpMethod.DELETE, null, Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(deleted.getHeaders().getETag()).isEqualTo("\"3\"");
        assertThat(metricDefinitionRepository.countByMetricSetId(set.getId())).isZero();
    }

    @Test
    @DisplayName(
            "A PUBLIC set write whose name exists in another set of a dependent suite is 409 METRIC_NAME_COLLISION")
    void publicSetWriteCollisionIsRefused() {
        MetricSet set = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        MetricSet neighbour = publicSetWithMetric("Taken");
        metaTestDataHelper.attachMetricSet(suite.getId(), set.getId());
        metaTestDataHelper.attachMetricSet(suite.getId(), neighbour.getId());

        ResponseEntity<Map<String, Object>> clashing =
                post("/metric-sets/" + set.getId() + "/metric-definitions", metric("taken"));

        assertThat(clashing.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(clashing.getBody()).containsEntry("code", "METRIC_NAME_COLLISION");
        assertThat((String) clashing.getBody().get("message")).contains(suite.getName());
        assertThat(metricDefinitionRepository.countByMetricSetId(set.getId())).isZero();
    }

    @Test
    @DisplayName("A duplicate name left behind by a concurrent write is flagged invalid on the suite's metric list")
    void concurrentDuplicateIsFlaggedOnRead() {
        MetricSet first = publicSetWithMetric("Taken");
        MetricSet second = publicSetWithMetric("taken");
        metaTestDataHelper.attachMetricSet(suite.getId(), first.getId());
        metaTestDataHelper.attachMetricSet(suite.getId(), second.getId());

        ResponseEntity<PageResponseDto<TestSuiteMetricDefinitionResponseDto>> suiteMetrics = restTemplate.exchange(
                apiUrl("/test-suites/" + suite.getId() + "/metric-definitions"),
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {});

        assertThat(suiteMetrics.getBody().getContent())
                .hasSize(2)
                .allSatisfy(m -> assertThat(m.isValid()).isFalse());
    }

    @Test
    @DisplayName(
            "A set-scoped write with a stale If-Match is 409 VERSION_CONFLICT and writes nothing; a current one passes")
    void setScopedWriteHonoursIfMatch() {
        MetricSet set = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        String base = "/metric-sets/" + set.getId() + "/metric-definitions";
        restTemplate.postForEntity(
                apiUrl(base), jsonEntity(metric("First")), TestSuiteMetricDefinitionResponseDto.class);

        ResponseEntity<Map<String, Object>> stale = restTemplate.exchange(
                apiUrl(base),
                HttpMethod.POST,
                ifMatchEntity("\"0\"", metric("Second")),
                new ParameterizedTypeReference<>() {});
        ResponseEntity<TestSuiteMetricDefinitionResponseDto> current = restTemplate.exchange(
                apiUrl(base),
                HttpMethod.POST,
                ifMatchEntity("\"1\"", metric("Third")),
                TestSuiteMetricDefinitionResponseDto.class);

        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stale.getBody()).containsEntry("code", "VERSION_CONFLICT");
        assertThat(current.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(current.getHeaders().getETag()).isEqualTo("\"2\"");
        assertThat(metricDefinitionRepository.findNamesByMetricSetIds(List.of(set.getId())))
                .containsExactlyInAnyOrder("First", "Third");
    }

    // ---------------------------------------------------------------- suite file references

    @Test
    @DisplayName("Publishing a set whose metric references suite files is 409 and the set stays PRIVATE")
    void publishWithSuiteFileReferenceIsRefused() {
        MetricSet privateSet = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        metaTestDataHelper.createMetricDefinitionInSet(
                privateSet.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "WithFile", suiteFileBinding(suite.getId()));

        ResponseEntity<Map<String, Object>> response = post(
                "/metric-sets/" + privateSet.getId() + "/publish",
                MetricSetPublishRequestDto.builder().name(uniqueName()).build());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("code", "FILE_REFERENCE_IN_SHARED_METRIC_SET");
        assertThat(metricSetRepository
                        .findById(privateSet.getId())
                        .orElseThrow()
                        .getVisibility())
                .isEqualTo(MetricSetVisibility.PRIVATE);
    }

    @Test
    @DisplayName("Writing a metric with a suite or dataset file reference into a PUBLIC set is 409; a public/ reference"
            + " is fine")
    void publicSetWriteWithSuiteFileReferenceIsRefused() {
        MetricSet set = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        String base = "/metric-sets/" + set.getId() + "/metric-definitions";

        ResponseEntity<Map<String, Object>> suiteRef =
                post(base, metricWithConstant("SuiteFile", "@ef/suites/" + suite.getId() + "/doc.pdf"));
        ResponseEntity<Map<String, Object>> datasetRef =
                post(base, metricWithConstant("DatasetFile", "@ef/datasets/" + UUID.randomUUID() + "/doc.pdf"));
        ResponseEntity<Map<String, Object>> publicRef = post(base, metricWithConstant("PublicFile", "public/doc.pdf"));

        assertThat(suiteRef.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(suiteRef.getBody()).containsEntry("code", "FILE_REFERENCE_IN_SHARED_METRIC_SET");
        assertThat(datasetRef.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(datasetRef.getBody()).containsEntry("code", "FILE_REFERENCE_IN_SHARED_METRIC_SET");
        assertThat(publicRef.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(metricDefinitionRepository.findNamesByMetricSetIds(List.of(set.getId())))
                .containsExactly("PublicFile");
    }

    @Test
    @DisplayName("Cloning a suite's private set into another suite is 409 when it references the first suite's files")
    void cloneIntoOtherSuiteWithForeignFileReferenceIsRefused() {
        MetricSet privateSet = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        metaTestDataHelper.createMetricDefinitionInSet(
                privateSet.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "WithFile", suiteFileBinding(suite.getId()));
        TestSuite other = metaTestDataHelper.createTestSuite("api-other-" + UUID.randomUUID());

        ResponseEntity<Map<String, Object>> response = post(
                "/metric-sets/" + privateSet.getId() + "/clone",
                MetricSetCloneRequestDto.builder().bindToSuiteId(other.getId()).build());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("code", "FILE_REFERENCE_IN_SHARED_METRIC_SET");
        assertThat(metricSetRepository.findAttachedPrivateSet(other.getId())).isEmpty();
    }

    // ---------------------------------------------------------------- clone

    @Test
    @DisplayName("POST clone without bindToSuiteId creates a PUBLIC '<name> (clone)' copy with fresh metric ids")
    void clonePublicCopy() {
        MetricSet source = publicSetWithMetric("M1");

        ResponseEntity<MetricSetResponseDto> response = restTemplate.postForEntity(
                apiUrl("/metric-sets/" + source.getId() + "/clone"),
                jsonEntity(new MetricSetCloneRequestDto()),
                MetricSetResponseDto.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        MetricSetResponseDto copy = response.getBody();
        assertThat(copy.getName()).endsWith(" (clone)");
        assertThat(copy.getVisibility()).isEqualTo(MetricSetVisibility.PUBLIC);
        List<TestSuiteMetricDefinition> copied = metricDefinitionRepository.findBatchByMetricSetId(copy.getId(), 0, 10);
        List<TestSuiteMetricDefinition> original =
                metricDefinitionRepository.findBatchByMetricSetId(source.getId(), 0, 10);
        assertThat(copied).extracting(TestSuiteMetricDefinition::getName).containsExactly("M1");
        assertThat(copied.get(0).getId()).isNotEqualTo(original.get(0).getId());
        assertThat(original).hasSize(1);
    }

    @Test
    @DisplayName("POST clone with bindToSuiteId merges into the suite's private set; a collision is 409")
    void cloneIntoSuitePrivateSet() {
        MetricSet source = publicSetWithMetric("M1");
        MetricSet ownPrivate = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        metaTestDataHelper.createMetricDefinitionInSet(ownPrivate.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "Own");
        MetricSetCloneRequestDto bound =
                MetricSetCloneRequestDto.builder().bindToSuiteId(suite.getId()).build();

        ResponseEntity<MetricSetResponseDto> merged = restTemplate.postForEntity(
                apiUrl("/metric-sets/" + source.getId() + "/clone"), jsonEntity(bound), MetricSetResponseDto.class);
        ResponseEntity<Map<String, Object>> again = post("/metric-sets/" + source.getId() + "/clone", bound);

        assertThat(merged.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(merged.getBody().getId()).isEqualTo(ownPrivate.getId());
        assertThat(metricDefinitionRepository.findNamesByMetricSetIds(List.of(ownPrivate.getId())))
                .containsExactlyInAnyOrder("Own", "M1");
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody()).containsEntry("code", "METRIC_NAME_COLLISION");
    }

    // ---------------------------------------------------------------- detach

    @Test
    @DisplayName("Detach with no private set makes the suite's own copy; the PUBLIC set and other suites are unchanged")
    void detachWithoutPrivateSet() {
        MetricSet shared = publicSetWithMetric("M1");
        TestSuite other = metaTestDataHelper.createTestSuite("api-other-" + UUID.randomUUID());
        metaTestDataHelper.attachMetricSet(suite.getId(), shared.getId());
        metaTestDataHelper.attachMetricSet(other.getId(), shared.getId());

        ResponseEntity<TestSuiteResponseDto> response = detach(shared.getId(), TestSuiteResponseDto.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        MetricSet ownPrivate =
                metricSetRepository.findAttachedPrivateSet(suite.getId()).orElseThrow();
        assertThat(response.getBody().getMetricSetIds()).containsExactly(ownPrivate.getId());
        assertThat(metricDefinitionRepository.findNamesByMetricSetIds(List.of(ownPrivate.getId())))
                .containsExactly("M1");
        assertThat(metricSetRepository.findDependents(shared.getId()))
                .extracting(dependent -> dependent.getId())
                .containsExactly(other.getId());
        assertThat(metricDefinitionRepository.countByMetricSetId(shared.getId()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Detach merges into the existing private set, and a name collision is 409 and changes nothing")
    void detachMergesAndRejectsCollision() {
        MetricSet ownPrivate = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        metaTestDataHelper.createMetricDefinitionInSet(ownPrivate.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, "M1");
        MetricSet merging = publicSetWithMetric("M2");
        MetricSet colliding = publicSetWithMetric("m1");
        metaTestDataHelper.attachMetricSet(suite.getId(), merging.getId());

        ResponseEntity<TestSuiteResponseDto> merged = detach(merging.getId(), TestSuiteResponseDto.class);

        assertThat(merged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(merged.getBody().getMetricSetIds()).containsExactly(ownPrivate.getId());
        assertThat(metricDefinitionRepository.findNamesByMetricSetIds(List.of(ownPrivate.getId())))
                .containsExactlyInAnyOrder("M1", "M2");

        // attached behind the API's back (the attach endpoint would refuse the colliding name)
        metaTestDataHelper.attachMetricSet(suite.getId(), colliding.getId());
        ResponseEntity<Map<String, Object>> collision =
                detach(colliding.getId(), new ParameterizedTypeReference<>() {});
        assertThat(collision.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(collision.getBody()).containsEntry("code", "METRIC_NAME_COLLISION");
        assertThat(metricSetRepository.isAttached(suite.getId(), colliding.getId()))
                .isTrue();
        assertThat(metricDefinitionRepository.countByMetricSetId(ownPrivate.getId()))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("Detach of a PRIVATE set or a set that is not attached is 409; an unknown set is 404")
    void detachInvalidTargets() {
        MetricSet ownPrivate = metaTestDataHelper.findOrCreatePrivateMetricSet(suite.getId());
        MetricSet notAttached = publicSetWithMetric("M");

        ResponseEntity<Map<String, Object>> privateSet =
                detach(ownPrivate.getId(), new ParameterizedTypeReference<>() {});
        ResponseEntity<Map<String, Object>> notAttachedResponse =
                detach(notAttached.getId(), new ParameterizedTypeReference<>() {});
        ResponseEntity<String> unknown = detach(UUID.randomUUID(), String.class);

        assertThat(privateSet.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(notAttachedResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ---------------------------------------------------------------- helpers

    private <T> ResponseEntity<T> detach(UUID setId, Class<T> type) {
        return restTemplate.postForEntity(
                apiUrl("/test-suites/" + suite.getId() + "/metric-sets/" + setId + "/detach"), null, type);
    }

    private <T> ResponseEntity<T> detach(UUID setId, ParameterizedTypeReference<T> type) {
        return restTemplate.exchange(
                apiUrl("/test-suites/" + suite.getId() + "/metric-sets/" + setId + "/detach"),
                HttpMethod.POST,
                null,
                type);
    }

    private ResponseEntity<Map<String, Object>> post(String path, Object body) {
        return restTemplate.exchange(
                apiUrl(path), HttpMethod.POST, jsonEntity(body), new ParameterizedTypeReference<>() {});
    }

    private <T> ResponseEntity<T> put(String path, String ifMatch, Object body, Class<T> type) {
        return restTemplate.exchange(apiUrl(path), HttpMethod.PUT, ifMatchEntity(ifMatch, body), type);
    }

    private <T> ResponseEntity<T> put(String path, String ifMatch, Object body, ParameterizedTypeReference<T> type) {
        return restTemplate.exchange(apiUrl(path), HttpMethod.PUT, ifMatchEntity(ifMatch, body), type);
    }

    private <T> HttpEntity<T> ifMatchEntity(String ifMatch, T body) {
        HttpEntity<T> base = jsonEntity(body);
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(base.getHeaders());
        headers.set(HttpHeaders.IF_MATCH, ifMatch);
        return new HttpEntity<>(body, headers);
    }

    private MetricSet publicSetWithMetric(String metricName) {
        MetricSet set = metaTestDataHelper.createMetricSet(uniqueName(), MetricSetVisibility.PUBLIC);
        metaTestDataHelper.createMetricDefinitionInSet(set.getId(), ACCURACY_ID, ACCURACY_VERSION_ID, metricName);
        return set;
    }

    private static String uniqueName() {
        return "api-set-" + UUID.randomUUID();
    }

    private static MetricSetRequestDto publicRequest(String name) {
        return MetricSetRequestDto.builder()
                .name(name)
                .description("api test")
                .visibility(MetricSetVisibility.PUBLIC)
                .build();
    }

    private static String suiteFileBinding(UUID suiteId) {
        return "[{\"property\":\"doc\",\"source\":{\"type\":\"Constant\",\"value\":\"@ef/suites/" + suiteId
                + "/doc.pdf\"}}]";
    }

    private static TestSuiteMetricDefinitionRequestDto metricWithConstant(String name, String value) {
        final TestSuiteMetricDefinitionRequestDto dto = metric(name);
        dto.setInputBindings(List.of(MetricParameterBindingDto.builder()
                .property("doc")
                .source(ConstantBindingSourceDto.builder().value(value).build())
                .build()));
        return dto;
    }

    private static TestSuiteMetricDefinitionRequestDto metric(String name) {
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
