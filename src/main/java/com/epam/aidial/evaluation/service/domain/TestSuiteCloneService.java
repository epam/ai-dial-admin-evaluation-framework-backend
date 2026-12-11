package com.epam.aidial.evaluation.service.domain;

import static com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext.TRANSACTION_TIMESTAMP_KEY;

import com.epam.aidial.evaluation.data.db.model.Dataset;
import com.epam.aidial.evaluation.data.db.model.DatasetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.DatasetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.FieldDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.RequestDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteCloneRequestDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteUpdateResultDto;
import com.epam.aidial.evaluation.runner.util.ValidationWarningsSerializer;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.exception.DatasetVisibilityErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.DatasetVisibilityRuleException;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationDetector;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMapper;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Clones a test suite's execution-time configuration. Test cases are NOT copied — they remain
 * owned by the dataset shared between the source and clone (or a different dataset if the user
 * overrides {@code datasetId}). Suite-level DIAL files referenced by {@code requestTemplate},
 * {@code inputBindings}, {@code argumentTemplate}, and metric definition bindings are copied to the new
 * suite's bucket; test-case-scoped files are not in scope. Post-clone validation is synchronous
 * only — no async {@code RevalidationTask} is spawned.
 */
@Slf4j
@Service
@LogExecution
public class TestSuiteCloneService {

    private final TestSuiteRepository testSuiteRepository;
    private final MetricSetCloneService metricSetCloneService;
    private final DatasetRepository datasetRepository;
    private final DatasetCloneService datasetCloneService;
    private final FileService fileService;
    private final TestSuiteMapper testSuiteMapper;
    private final SuiteValidationService suiteValidationService;
    private final DatasetSchemaProvider datasetSchemaProvider;
    private final AuthorResolver authorResolver;
    private final Clock clock;
    private final EndpointSchemaRefResolver endpointSchemaRefResolver;
    private final ValidationWarningsSerializer warningsSerializer;
    private final TestSuiteRequestValidator testSuiteRequestValidator;
    private final TransactionTemplate transactionTemplate;

    public TestSuiteCloneService(
            TestSuiteRepository testSuiteRepository,
            MetricSetCloneService metricSetCloneService,
            DatasetRepository datasetRepository,
            DatasetCloneService datasetCloneService,
            FileService fileService,
            TestSuiteMapper testSuiteMapper,
            SuiteValidationService suiteValidationService,
            DatasetSchemaProvider datasetSchemaProvider,
            AuthorResolver authorResolver,
            @Qualifier("metaTransactionManager") PlatformTransactionManager transactionManager,
            Clock clock,
            EndpointSchemaRefResolver endpointSchemaRefResolver,
            ValidationWarningsSerializer warningsSerializer,
            TestSuiteRequestValidator testSuiteRequestValidator) {
        this.testSuiteRepository = testSuiteRepository;
        this.metricSetCloneService = metricSetCloneService;
        this.datasetRepository = datasetRepository;
        this.datasetCloneService = datasetCloneService;
        this.fileService = fileService;
        this.testSuiteMapper = testSuiteMapper;
        this.suiteValidationService = suiteValidationService;
        this.datasetSchemaProvider = datasetSchemaProvider;
        this.authorResolver = authorResolver;
        this.clock = clock;
        this.endpointSchemaRefResolver = endpointSchemaRefResolver;
        this.warningsSerializer = warningsSerializer;
        this.testSuiteRequestValidator = testSuiteRequestValidator;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Clones a test suite's configuration and TSMDs. Test cases are not copied — the cloned suite
     * references the same dataset (or {@code dto.datasetId} when supplied). Validation runs
     * synchronously; the response's {@code revalidationTask} is always {@code null}.
     */
    public TestSuiteUpdateResultDto clone(UUID sourceId, TestSuiteCloneRequestDto dto, Jwt jwt) {
        log.info("Cloning TestSuite {} to new suite with name '{}'", sourceId, dto.getName());
        // Step 1: Fetch source suite or 404
        final TestSuite sourceSuite = testSuiteRepository
                .findById(sourceId)
                .orElseThrow(() -> new EntityNotFoundException("TestSuite not found with id: " + sourceId));

        final UUID sourceDatasetId = sourceSuite.getDatasetId();
        final Dataset sourceDataset = sourceDatasetId != null
                ? datasetRepository.findById(sourceDatasetId).orElse(null)
                : null;

        final boolean clonePrivateDataset =
                sourceDataset != null && sourceDataset.getVisibility() == DatasetVisibility.PRIVATE;

        final UUID datasetIdOverride = dto.getDatasetId();

        if (clonePrivateDataset && datasetIdOverride != null && !datasetIdOverride.equals(sourceDatasetId)) {
            throw new DatasetVisibilityRuleException(
                    DatasetVisibilityErrorCode.PRIVATE_DATASET_REBIND_FORBIDDEN,
                    "Cannot rebind a clone to a different dataset when the source suite is bound to a PRIVATE "
                            + "dataset. Omit datasetId (the PRIVATE dataset is cloned automatically) or pass the "
                            + "source suite's dataset id.");
        }

        if (datasetIdOverride != null && !datasetRepository.existsById(datasetIdOverride)) {
            throw new EntityNotFoundException("Dataset for override not found by id: " + datasetIdOverride);
        }

        // Resolve (and validate) the Metric Sets the clone gets before any file copy or write.
        final MetricSetCloneService.SuiteCloneSets metricSets =
                metricSetCloneService.planSuiteClone(sourceId, dto.getMetricSetIds());

        final UUID newSuiteId = UUID.randomUUID();
        final String createdBy = authorResolver.getCreatedBy(jwt);

        final UUID newDatasetId = clonePrivateDataset ? UUID.randomUUID() : null;

        // Step 3: Build new suite entity with overrides + suite-level file ref rewriting
        final TestSuite newSuiteEntity = testSuiteMapper.toCloneEntity(sourceSuite, dto, newSuiteId, createdBy);
        if (clonePrivateDataset) {
            newSuiteEntity.setDatasetId(newDatasetId);
        }

        boolean cloneSucceeded = false;
        try {
            fileService.copyFilesBetweenSuites(sourceId, newSuiteEntity.getId());

            if (clonePrivateDataset) {
                datasetCloneService.copyDatasetFiles(sourceDataset.getId(), newDatasetId);
            }

            /*
             in case of private dataset - validate against existing source dataset, otherwise take id of
             existing/re-assigned public dataset
            */
            final UUID datasetToValidateAgainst =
                    clonePrivateDataset ? sourceDataset.getId() : newSuiteEntity.getDatasetId();
            applySuiteValidation(newSuiteEntity, datasetToValidateAgainst, metricSets);

            final long cloneTimestamp = clock.millis();
            final List<UUID> attachedSetIds = executeDbWrites(
                    newSuiteEntity,
                    sourceId,
                    newSuiteEntity.getId(),
                    cloneTimestamp,
                    clonePrivateDataset ? sourceDataset : null,
                    newDatasetId,
                    createdBy,
                    metricSets);

            cloneSucceeded = true;
            return TestSuiteUpdateResultDto.builder()
                    .suite(testSuiteMapper.toDto(newSuiteEntity, attachedSetIds))
                    .revalidationTask(null)
                    .build();
        } catch (DataIntegrityViolationException ex) {
            UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                    ex, "A test suite with name '" + dto.getName() + "' already exists", dto.getName());
            throw ex;
        } finally {
            if (!cloneSucceeded) {
                // DB rows roll back with the transaction; only the non-transactional DIAL files copied
                // before the transaction need explicit best-effort cleanup.
                fileService.deleteAllBySuiteId(newSuiteEntity.getId());
                if (clonePrivateDataset) {
                    fileService.deleteAllByDatasetId(newDatasetId);
                }
            }
        }
    }

    /**
     * Applies synchronous suite-level validation against the dataset schema identified by
     * {@code schemaDatasetId}. When auto-cloning a PRIVATE dataset the cloned row does not exist yet,
     * so the caller passes the source dataset id (the clone's schema is identical); otherwise this is
     * the resolved/override dataset id bound to the suite.
     *
     * <p>Runs the same hard-validation set {@code TestSuiteService.create}/{@code update} run
     * ({@code validateSuiteTypeFields}, {@code validateTestSuiteSchemas}, {@code validateTemplateLimits})
     * against the effective post-override dto — {@code toRequestDto(entity)} already reflects
     * request #0's overrides plus the inherited (file-ref-rewritten) {@code additionalRequests} — so a
     * clone that would 400 on create/update (cross-request duplicate columns, union cap, reserved
     * names, oversized templates/bindings) also 400s here instead of silently persisting an invalid
     * suite. Soft validation ({@code SuiteValidationService}) runs afterwards; the clone receives the metric
     * definitions of its planned Metric Sets (the source's, unless {@code metricSetIds} overrides them), so score
     * metric references are checked against those names.
     */
    private void applySuiteValidation(
            TestSuite entity, UUID schemaDatasetId, MetricSetCloneService.SuiteCloneSets metricSets) {
        TestSuiteRequestDto dto = testSuiteMapper.toRequestDto(entity);

        testSuiteRequestValidator.validateSuiteTypeFields(dto);
        testSuiteRequestValidator.validateTestSuiteSchemas(dto);
        testSuiteRequestValidator.validateTemplateLimits(dto);
        testSuiteRequestValidator.validateTestCaseOverallScore(dto);

        // Normalize nulls to empty lists (mirrors normalizeRequest() in TestSuiteService)
        if (dto.getInputBindings() == null) {
            dto.setInputBindings(List.of());
        }
        if (dto.getResponseColumns() == null) {
            dto.setResponseColumns(List.of());
        }
        dto.setEndpointRef(endpointSchemaRefResolver.resolve(dto.getEndpointRef()));
        if (dto.getAdditionalRequests() != null) {
            for (RequestDefinitionDto request : dto.getAdditionalRequests()) {
                if (request != null) {
                    request.setEndpointRef(endpointSchemaRefResolver.resolve(request.getEndpointRef()));
                }
            }
        }

        List<FieldDefinitionDto> datasetSchema =
                schemaDatasetId != null ? datasetSchemaProvider.getSchema(schemaDatasetId) : List.of();
        ValidationResult result = suiteValidationService.withScoreReferences(
                suiteValidationService.validateSuite(dto, null, datasetSchema),
                entity,
                metricSetCloneService.namesOf(metricSets));

        entity.setValid(result.isValid());
        entity.setValidationWarnings(warningsSerializer.serializeWarnings(result.getWarnings()));
    }

    /**
     * Executes the suite row and Metric Set writes in a single transaction: PUBLIC sets are attached by
     * reference, the source's PRIVATE set is copied into a new private set of the clone with suite file
     * references rewritten from the source suite's path to the new suite's path. Test cases are owned by the
     * dataset and shared between source and clone, so none are copied.
     *
     * @return the ids of every Metric Set attached to the clone
     */
    private List<UUID> executeDbWrites(
            TestSuite newSuiteEntity,
            UUID sourceId,
            UUID newId,
            long cloneTimestamp,
            Dataset datasetToClone,
            UUID newDatasetId,
            String createdBy,
            MetricSetCloneService.SuiteCloneSets metricSets) {
        String sourcePrefix = "@ef/suites/" + sourceId + "/";
        String targetPrefix = "@ef/suites/" + newId + "/";

        boolean timestampBound = false;
        if (!TransactionSynchronizationManager.hasResource(TRANSACTION_TIMESTAMP_KEY)) {
            TransactionSynchronizationManager.bindResource(TRANSACTION_TIMESTAMP_KEY, cloneTimestamp);
            timestampBound = true;
        }
        try {
            return transactionTemplate.execute(status -> {
                // 5pre: When auto-cloning, clone the dataset + its test cases first (joins this tx).
                if (datasetToClone != null) {
                    datasetCloneService.cloneRowAndTestCases(
                            datasetToClone,
                            newDatasetId,
                            datasetCloneService.deriveCloneName(datasetToClone.getName()),
                            datasetToClone.getDescription(),
                            createdBy,
                            cloneTimestamp,
                            DatasetVisibility.PRIVATE);
                }

                // 5a: Insert new suite
                testSuiteRepository.createWithId(newSuiteEntity, cloneTimestamp);

                // 5b: Attach PUBLIC sets, copy the PRIVATE set (collision-checked across the resulting sets)
                return metricSetCloneService.applySuiteClone(metricSets, newId, sourcePrefix, targetPrefix, createdBy);
            });
        } finally {
            if (timestampBound) {
                TransactionSynchronizationManager.unbindResourceIfPossible(TRANSACTION_TIMESTAMP_KEY);
            }
        }
    }
}
