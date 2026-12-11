package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.DatasetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.runner.dto.FieldDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteCloneRequestDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteResponseDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteUpdateResultDto;
import com.epam.aidial.evaluation.runner.exception.ValidationException;
import com.epam.aidial.evaluation.runner.model.SuiteType;
import com.epam.aidial.evaluation.runner.util.ValidationWarningsSerializer;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationException;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMapper;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

@DisplayName("TestSuiteCloneService — clone() orchestration")
@ExtendWith(MockitoExtension.class)
class TestSuiteCloneServiceTest {

    @Mock
    private TestSuiteRepository testSuiteRepository;

    @Mock
    private MetricSetCloneService metricSetCloneService;

    @Mock
    private DatasetRepository datasetRepository;

    @Mock
    private DatasetCloneService datasetCloneService;

    @Mock
    private FileService fileService;

    @Mock
    private TestSuiteMapper testSuiteMapper;

    @Mock
    private SuiteValidationService suiteValidationService;

    @Mock
    private DatasetSchemaProvider datasetSchemaProvider;

    @Mock
    private AuthorResolver authorResolver;

    @Mock
    private PlatformTransactionManager metaTransactionManager;

    @Mock
    private EndpointSchemaRefResolver endpointSchemaRefResolver;

    @Mock
    private ValidationWarningsSerializer warningsSerializer;

    @Mock
    private TestSuiteRequestValidator testSuiteRequestValidator;

    private static final MetricSetCloneService.SuiteCloneSets NO_SETS =
            new MetricSetCloneService.SuiteCloneSets(List.of(), null);

    private TestSuiteCloneService service;
    private final Clock clock = Clock.fixed(Instant.ofEpochMilli(1_000_000L), ZoneOffset.UTC);

    private final UUID sourceId = UUID.randomUUID();
    private final UUID sourceDatasetId = UUID.randomUUID();
    private final String cloneName = "My Clone";

    @BeforeEach
    void setUp() {
        TransactionStatus txStatus = mock(TransactionStatus.class);
        lenient().when(metaTransactionManager.getTransaction(any())).thenReturn(txStatus);
        lenient().when(metricSetCloneService.planSuiteClone(any(), any())).thenReturn(NO_SETS);
        lenient().when(metricSetCloneService.namesOf(any())).thenReturn(Set.of());
        lenient()
                .when(metricSetCloneService.applySuiteClone(any(), any(), any(), any(), any()))
                .thenReturn(List.of());

        service = new TestSuiteCloneService(
                testSuiteRepository,
                metricSetCloneService,
                datasetRepository,
                datasetCloneService,
                fileService,
                testSuiteMapper,
                suiteValidationService,
                datasetSchemaProvider,
                authorResolver,
                metaTransactionManager,
                clock,
                endpointSchemaRefResolver,
                warningsSerializer,
                testSuiteRequestValidator);
    }

    // -----------------------------------------------------------------------
    // (a) Successful clone — file cleanup must NOT run; revalidationTask is null
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("(a) successful clone does not trigger file cleanup and returns null revalidationTask")
    void clone_doesNotCleanupFiles_onSuccess() {
        TestSuite source = buildSource();
        TestSuite newEntity = buildNewEntity(source);
        TestSuiteResponseDto expectedDto = TestSuiteResponseDto.builder()
                .id(newEntity.getId())
                .name(newEntity.getName())
                .build();

        setUpSuccessfulClone(source, newEntity, expectedDto);

        TestSuiteCloneRequestDto dto = cloneRequestWithNameOnly();
        TestSuiteUpdateResultDto result = service.clone(sourceId, dto, null);

        assertThat(result.getSuite()).isEqualTo(expectedDto);
        // Clone does not spawn an async revalidation task — validation is synchronous
        assertThat(result.getRevalidationTask()).isNull();
        verify(fileService, never()).deleteAllBySuiteId(any());
    }

    // -----------------------------------------------------------------------
    // (b) DataIntegrityViolationException → cleanup + UniqueConstraintViolationException
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("(b) DataIntegrityViolationException triggers cleanup and rethrows as unique violation")
    void clone_cleansUpFiles_andRethrows_asUniqueViolation_onDataIntegrityViolation() {
        TestSuite source = buildSource();
        UUID newId = UUID.randomUUID();
        TestSuite newEntity = buildNewEntityWithId(source, newId);

        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(authorResolver.getCreatedBy(any())).thenReturn("user");
        when(testSuiteMapper.toCloneEntity(any(), any(), any(), any())).thenReturn(newEntity);
        when(fileService.copyFilesBetweenSuites(any(), any())).thenReturn(List.of());
        setUpValidationChain(newEntity);

        // createWithId throws a unique constraint violation; batch loops are never reached
        SQLException sqlEx = new SQLException("Duplicate key", "23505");
        DataIntegrityViolationException div = new DataIntegrityViolationException("Duplicate", sqlEx);
        doThrow(div).when(testSuiteRepository).createWithId(any(), anyLong());

        TestSuiteCloneRequestDto dto =
                TestSuiteCloneRequestDto.builder().name(cloneName).build();
        assertThatThrownBy(() -> service.clone(sourceId, dto, null))
                .isInstanceOf(UniqueConstraintViolationException.class)
                .hasMessageContaining(cloneName);

        verify(fileService).deleteAllBySuiteId(newEntity.getId());
    }

    // -----------------------------------------------------------------------
    // (c) Unexpected runtime exception → cleanup + rethrow
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("(c) unexpected runtime exception triggers cleanup and rethrows")
    void clone_cleansUpFiles_andRethrows_onUnexpectedException() {
        TestSuite source = buildSource();
        UUID newId = UUID.randomUUID();
        TestSuite newEntity = buildNewEntityWithId(source, newId);

        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(authorResolver.getCreatedBy(any())).thenReturn("user");
        when(testSuiteMapper.toCloneEntity(any(), any(), any(), any())).thenReturn(newEntity);
        when(fileService.copyFilesBetweenSuites(any(), any())).thenReturn(List.of());
        setUpValidationChain(newEntity);

        // createWithId throws; batch loops are never reached
        RuntimeException unexpected = new RuntimeException("Something went wrong");
        doThrow(unexpected).when(testSuiteRepository).createWithId(any(), anyLong());

        assertThatThrownBy(() -> service.clone(sourceId, cloneRequestWithNameOnly(), null))
                .isSameAs(unexpected);

        verify(fileService).deleteAllBySuiteId(newEntity.getId());
    }

    // -----------------------------------------------------------------------
    // (c2) Hard validation failure (clone enforces the same hard-validation set as create/update)
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("(c2) hard validation failure (e.g. cross-request duplicate column) propagates as "
            + "ValidationException, before any DB write, with file cleanup")
    void clone_hardValidationFailure_propagatesBeforeAnyDbWrite() {
        TestSuite source = buildSource();
        TestSuite newEntity = buildNewEntity(source);

        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(authorResolver.getCreatedBy(any())).thenReturn("user");
        when(testSuiteMapper.toCloneEntity(any(), any(), any(), any())).thenReturn(newEntity);
        when(fileService.copyFilesBetweenSuites(any(), any())).thenReturn(List.of());

        TestSuiteRequestDto requestDto = TestSuiteRequestDto.builder()
                .name(newEntity.getName())
                .suiteType(newEntity.getSuiteType())
                .datasetId(newEntity.getDatasetId())
                .build();
        when(testSuiteMapper.toRequestDto(newEntity)).thenReturn(requestDto);
        doThrow(new ValidationException("responseColumns: duplicate column name 'answer' (additionalRequests[0]"
                        + ".responseColumns[0])"))
                .when(testSuiteRequestValidator)
                .validateTestSuiteSchemas(requestDto);

        assertThatThrownBy(() -> service.clone(sourceId, cloneRequestWithNameOnly(), null))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("duplicate column name");

        verify(testSuiteRepository, never()).createWithId(any(), anyLong());
        verify(fileService).deleteAllBySuiteId(newEntity.getId());
    }

    // -----------------------------------------------------------------------
    // (d) AuthorResolver called with the supplied JWT
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("(d) AuthorResolver is called with the supplied JWT argument")
    void clone_callsAuthorResolver_withJwt() {
        TestSuite source = buildSource();
        TestSuite newEntity = buildNewEntity(source);
        TestSuiteResponseDto expectedDto = TestSuiteResponseDto.builder()
                .id(newEntity.getId())
                .name(newEntity.getName())
                .build();
        Jwt jwt = mock(Jwt.class);

        setUpSuccessfulClone(source, newEntity, expectedDto);
        when(authorResolver.getCreatedBy(jwt)).thenReturn("jwt-user");

        service.clone(sourceId, cloneRequestWithNameOnly(), jwt);

        verify(authorResolver).getCreatedBy(jwt);
    }

    // -----------------------------------------------------------------------
    // (f) Unbound source (datasetId == null) → validates against empty schema, no NPE
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("(f) cloning an unbound source validates against empty schema without calling DatasetSchemaProvider")
    void clone_unboundSource_validatesAgainstEmptySchema_andNeverResolvesSchema() {
        TestSuite source = buildSource();
        source.setDatasetId(null);
        UUID newId = UUID.randomUUID();
        TestSuite newEntity = buildNewEntityWithId(source, newId);
        newEntity.setDatasetId(null);

        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(authorResolver.getCreatedBy(any())).thenReturn("user");
        when(testSuiteMapper.toCloneEntity(any(), any(), any(), any())).thenReturn(newEntity);

        TestSuiteRequestDto requestDto = TestSuiteRequestDto.builder()
                .name(newEntity.getName())
                .suiteType(newEntity.getSuiteType())
                .datasetId(null)
                .inputBindings(List.of())
                .responseColumns(List.of())
                .build();
        when(testSuiteMapper.toRequestDto(newEntity)).thenReturn(requestDto);
        when(endpointSchemaRefResolver.resolve(any())).thenAnswer(inv -> inv.getArgument(0));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FieldDefinitionDto>> schemaCaptor = ArgumentCaptor.forClass(List.class);
        when(suiteValidationService.validateSuite(any(TestSuiteRequestDto.class), isNull(), schemaCaptor.capture()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());
        when(suiteValidationService.withScoreReferences(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(warningsSerializer.serializeWarnings(anyList())).thenReturn("[]");
        when(testSuiteMapper.toDto(eq(newEntity), anyList()))
                .thenReturn(TestSuiteResponseDto.builder().build());

        TestSuiteUpdateResultDto result = service.clone(sourceId, cloneRequestWithNameOnly(), null);

        assertThat(result.getSuite()).isNotNull();
        // No dataset bound → schema resolution is skipped entirely (the NPE source)
        verify(datasetSchemaProvider, never()).getSchema(any());
        // Validation still runs, against an empty schema
        assertThat(schemaCaptor.getValue()).isEmpty();
    }

    @Test
    @DisplayName("(f2) pre-insert validation receives the metric names of the planned Metric Sets")
    void clone_validatesAgainstPlannedMetricNames() {
        TestSuite source = buildSource();
        source.setDatasetId(null);
        UUID newId = UUID.randomUUID();
        TestSuite newEntity = buildNewEntityWithId(source, newId);
        newEntity.setDatasetId(null);
        Set<String> plannedNames = Set.of("accuracy", "f1");
        MetricSetCloneService.SuiteCloneSets plan = new MetricSetCloneService.SuiteCloneSets(List.of(), null);

        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(authorResolver.getCreatedBy(any())).thenReturn("user");
        when(testSuiteMapper.toCloneEntity(any(), any(), any(), any())).thenReturn(newEntity);
        when(testSuiteMapper.toRequestDto(newEntity))
                .thenReturn(TestSuiteRequestDto.builder()
                        .name(newEntity.getName())
                        .suiteType(newEntity.getSuiteType())
                        .inputBindings(List.of())
                        .responseColumns(List.of())
                        .build());
        when(endpointSchemaRefResolver.resolve(any())).thenAnswer(inv -> inv.getArgument(0));
        when(suiteValidationService.validateSuite(any(TestSuiteRequestDto.class), isNull(), anyList()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());
        when(suiteValidationService.withScoreReferences(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(warningsSerializer.serializeWarnings(anyList())).thenReturn("[]");
        when(metricSetCloneService.planSuiteClone(sourceId, null)).thenReturn(plan);
        when(metricSetCloneService.namesOf(plan)).thenReturn(plannedNames);
        when(testSuiteMapper.toDto(eq(newEntity), anyList()))
                .thenReturn(TestSuiteResponseDto.builder().build());

        service.clone(sourceId, cloneRequestWithNameOnly(), null);

        verify(suiteValidationService).withScoreReferences(any(), eq(newEntity), eq(plannedNames));
    }

    @Test
    @DisplayName("(f3) the metricSetIds override is forwarded to the plan and the attached ids reach the response")
    void clone_forwardsMetricSetIdsOverride_andReturnsAttachedSetIds() {
        TestSuite source = buildSource();
        TestSuite newEntity = buildNewEntity(source);
        UUID overrideSet = UUID.randomUUID();
        MetricSetCloneService.SuiteCloneSets plan =
                new MetricSetCloneService.SuiteCloneSets(List.of(overrideSet), null);
        TestSuiteResponseDto expected =
                TestSuiteResponseDto.builder().id(newEntity.getId()).build();
        setUpSuccessfulClone(source, newEntity, expected);
        when(metricSetCloneService.planSuiteClone(sourceId, List.of(overrideSet)))
                .thenReturn(plan);
        when(metricSetCloneService.applySuiteClone(eq(plan), eq(newEntity.getId()), any(), any(), any()))
                .thenReturn(List.of(overrideSet));
        when(testSuiteMapper.toDto(newEntity, List.of(overrideSet))).thenReturn(expected);

        TestSuiteUpdateResultDto result = service.clone(
                sourceId,
                TestSuiteCloneRequestDto.builder()
                        .name(cloneName)
                        .metricSetIds(List.of(overrideSet))
                        .build(),
                null);

        assertThat(result.getSuite()).isEqualTo(expected);
        verify(metricSetCloneService).planSuiteClone(sourceId, List.of(overrideSet));
    }

    // -----------------------------------------------------------------------
    // Source not found → 404
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("throws EntityNotFoundException when source suite does not exist")
    void clone_throws404_whenSourceNotFound() {
        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.clone(sourceId, cloneRequestWithNameOnly(), null))
                .isInstanceOf(EntityNotFoundException.class);

        verify(fileService, never()).copyFilesBetweenSuites(any(), any());
        verify(fileService, never()).deleteAllBySuiteId(any());
    }

    // -----------------------------------------------------------------------
    // Optional datasetId override absent → 404
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("throws EntityNotFoundException when DTO datasetId override does not exist")
    void clone_throws404_whenOverrideDatasetMissing() {
        UUID overrideDatasetId = UUID.randomUUID();
        TestSuite source = buildSource();

        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(datasetRepository.existsById(overrideDatasetId)).thenReturn(false);

        TestSuiteCloneRequestDto dto = TestSuiteCloneRequestDto.builder()
                .name(cloneName)
                .datasetId(overrideDatasetId)
                .build();

        assertThatThrownBy(() -> service.clone(sourceId, dto, null))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessageContaining(overrideDatasetId.toString());

        verify(fileService, never()).copyFilesBetweenSuites(any(), any());
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private TestSuite buildSource() {
        return TestSuite.builder()
                .id(sourceId)
                .name("Source Suite")
                .description("Source desc")
                .suiteType(SuiteType.DEPLOYMENT)
                .datasetId(sourceDatasetId)
                .deploymentRef("{\"id\":\"d1\"}")
                .endpointRef("{\"method\":\"POST\",\"relativeUrlPattern\":\"/v1/chat\"}")
                .responseColumns("[]")
                .inputBindings("[]")
                .valid(true)
                .validationWarnings("[]")
                .version(1L)
                .createdBy("original")
                .build();
    }

    private TestSuite buildNewEntity(TestSuite source) {
        return buildNewEntityWithId(source, UUID.randomUUID());
    }

    private TestSuite buildNewEntityWithId(TestSuite source, UUID newId) {
        return TestSuite.builder()
                .id(newId)
                .name(cloneName)
                .description(source.getDescription())
                .suiteType(source.getSuiteType())
                .datasetId(source.getDatasetId())
                .deploymentRef(source.getDeploymentRef())
                .endpointRef(source.getEndpointRef())
                .responseColumns(source.getResponseColumns())
                .inputBindings(source.getInputBindings())
                .version(0L)
                .createdBy("user")
                .build();
    }

    private void setUpSuccessfulClone(TestSuite source, TestSuite newEntity, TestSuiteResponseDto responseDto) {
        when(testSuiteRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(authorResolver.getCreatedBy(any())).thenReturn("user");
        when(testSuiteMapper.toCloneEntity(any(), any(), any(), any())).thenReturn(newEntity);
        when(fileService.copyFilesBetweenSuites(any(), any())).thenReturn(List.of());
        setUpValidationChain(newEntity);
        when(testSuiteMapper.toDto(eq(newEntity), anyList())).thenReturn(responseDto);
    }

    private void setUpValidationChain(TestSuite entity) {
        TestSuiteRequestDto requestDto = TestSuiteRequestDto.builder()
                .name(entity.getName())
                .suiteType(entity.getSuiteType())
                .datasetId(entity.getDatasetId())
                .inputBindings(List.of())
                .responseColumns(List.of())
                .build();
        when(testSuiteMapper.toRequestDto(entity)).thenReturn(requestDto);
        when(endpointSchemaRefResolver.resolve(any())).thenAnswer(inv -> inv.getArgument(0));
        when(datasetSchemaProvider.getSchema(entity.getDatasetId())).thenReturn(List.of());
        when(suiteValidationService.validateSuite(any(TestSuiteRequestDto.class), isNull(), anyList()))
                .thenReturn(ValidationResult.builder()
                        .valid(true)
                        .warnings(List.of())
                        .build());
        when(suiteValidationService.withScoreReferences(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(warningsSerializer.serializeWarnings(anyList())).thenReturn("[]");
    }

    private TestSuiteCloneRequestDto cloneRequestWithNameOnly() {
        return TestSuiteCloneRequestDto.builder().name(cloneName).build();
    }
}
