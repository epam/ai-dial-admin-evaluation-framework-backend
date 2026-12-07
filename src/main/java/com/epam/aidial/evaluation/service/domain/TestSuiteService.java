package com.epam.aidial.evaluation.service.domain;

import static com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext.TRANSACTION_TIMESTAMP_KEY;

import com.epam.aidial.evaluation.data.db.exception.InvalidFilterException;
import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.model.Dataset;
import com.epam.aidial.evaluation.data.db.model.DatasetVisibility;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.query.service.QueryDslRunnableTestCaseSelector;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.FieldDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.runner.dto.RequestDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.ResponseColumnDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.SchemaFieldType;
import com.epam.aidial.evaluation.runner.dto.TestSuiteResponseDto;
import com.epam.aidial.evaluation.runner.model.SuiteType;
import com.epam.aidial.evaluation.runner.util.ValidationWarningsSerializer;
import com.epam.aidial.evaluation.service.domain.dto.DatasetDependentSuiteDto;
import com.epam.aidial.evaluation.service.domain.dto.DatasetDetachRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteDeleteResponseDto;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.ValidationResult;
import com.epam.aidial.evaluation.service.domain.dto.page.PageResponseMapper;
import com.epam.aidial.evaluation.service.domain.exception.DatasetVisibilityErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.DatasetVisibilityRuleException;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.FilterValidationException;
import com.epam.aidial.evaluation.service.domain.exception.UniqueConstraintViolationDetector;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import com.epam.aidial.evaluation.service.domain.filter.FilterParser;
import com.epam.aidial.evaluation.service.domain.mapper.JsonbMapper;
import com.epam.aidial.evaluation.service.domain.mapper.TestSuiteMapper;
import com.epam.aidial.evaluation.service.domain.sort.SortParser;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Service
@LogExecution
@RequiredArgsConstructor
public class TestSuiteService {

    private final TestSuiteRepository testSuiteRepository;
    private final DatasetQueryService datasetQueryService;
    private final DatasetCascadeService datasetCascadeService;
    private final DatasetCloneService datasetCloneService;
    private final TestSuiteMapper testSuiteMapper;
    private final JsonbMapper jsonbMapper;
    private final AuthorResolver authorResolver;
    private final EndpointSchemaRefResolver endpointSchemaRefResolver;
    private final SuiteValidationService suiteValidationService;
    private final DatasetSchemaProvider datasetSchemaProvider;
    private final QueryDslRunnableTestCaseSelector runnableTestCaseSelector;
    private final TestSuiteMetricDefinitionService testSuiteMetricDefinitionService;
    private final FileService fileService;
    private final Clock clock;
    private final TestSuiteRunService testSuiteRunService;
    private final TestSuiteScheduleCleanupService scheduleCleanupService;

    @Qualifier("metaTransactionManager")
    private final PlatformTransactionManager metaTransactionManager;

    private final SortParser sortParser;
    private final FilterParser filterParser;
    private final ValidationWarningsSerializer warningsSerializer;
    private final ObjectMapper objectMapper;
    private final TestSuiteRequestValidator testSuiteRequestValidator;
    private final ResponseColumnUnionResolver responseColumnUnionResolver;

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public PageResponseDto<TestSuiteResponseDto> getAll(
            int page, int size, List<String> sort, List<String> filter, boolean includeTotalCount) {
        PageRequest pageRequest = PageRequest.builder()
                .page(page)
                .size(size)
                .sort(sortParser.parse(sort != null ? sort : List.of()))
                .build();
        List<FilterCondition> filters = filterParser.parse(filter != null ? filter : List.of());
        return getAll(pageRequest, filters, includeTotalCount);
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public PageResponseDto<TestSuiteResponseDto> getAll(PageRequest pageRequest, boolean includeTotalCount) {
        return getAll(pageRequest, List.of(), includeTotalCount);
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public PageResponseDto<TestSuiteResponseDto> getAll(
            PageRequest pageRequest, List<FilterCondition> filters, boolean includeTotalCount) {
        log.debug(
                "Fetching all TestSuites with pagination: page={}, size={}",
                pageRequest.getPage(),
                pageRequest.getSize());
        List<FilterCondition> safeFilters = filters != null ? filters : List.of();
        try {
            Page<TestSuite> testSuitePage = testSuiteRepository.findAll(pageRequest, safeFilters, includeTotalCount);
            return PageResponseMapper.from(testSuitePage, testSuiteMapper::toDto, includeTotalCount);
        } catch (InvalidFilterException ex) {
            throw new FilterValidationException(ex.getMessage(), ex.getDetails());
        }
    }

    /** Ids of the suites matching the filters; an invalid filter is a {@link FilterValidationException}. */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<UUID> findIds(List<FilterCondition> filters) {
        try {
            return testSuiteRepository.findIds(filters != null ? filters : List.of());
        } catch (InvalidFilterException ex) {
            throw new FilterValidationException(ex.getMessage(), ex.getDetails());
        }
    }

    /** One bulk read of id, name, suite type and target reference columns; other fields are unset. */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<TestSuite> findByIds(Collection<UUID> ids) {
        return testSuiteRepository.findByIds(ids);
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public boolean existsById(UUID id) {
        return testSuiteRepository.existsById(id);
    }

    @Transactional(value = "metaTransactionManager", readOnly = true)
    public TestSuiteResponseDto getById(UUID id) {
        log.debug("Fetching TestSuite by id: {}", id);
        return testSuiteRepository
                .findById(id)
                .map(testSuiteMapper::toDto)
                .orElseThrow(() -> new EntityNotFoundException("TestSuite not found with id: " + id));
    }

    @Transactional("metaTransactionManager")
    public TestSuiteResponseDto create(TestSuiteRequestDto testSuiteRequestDto, Jwt jwt) {
        log.info("Creating new TestSuite with name: {}", testSuiteRequestDto.getName());
        testSuiteRequestValidator.validateSuiteTypeFields(testSuiteRequestDto);
        testSuiteRequestValidator.validateTestSuiteSchemas(testSuiteRequestDto);
        testSuiteRequestValidator.validateTemplateLimits(testSuiteRequestDto);
        testSuiteRequestValidator.validateTestCaseOverallScore(testSuiteRequestDto);
        validateTargetPrivateDatasetFree(null, testSuiteRequestDto.getDatasetId());
        // Suites may be created in the unbound state (datasetId == null); the schema is empty
        // and the suite cannot run until a datasetId is set.
        List<FieldDefinitionDto> datasetSchema = testSuiteRequestDto.getDatasetId() != null
                ? datasetSchemaProvider.getSchema(testSuiteRequestDto.getDatasetId())
                : List.of();
        String createdBy = authorResolver.getCreatedBy(jwt);
        TestSuiteRequestDto normalized = normalizeRequest(testSuiteRequestDto);
        validateTestCaseFilter(testSuiteRequestDto.getDatasetId(), normalized.getTestCaseFilter());
        TestSuite testSuite = testSuiteMapper.toEntity(normalized, createdBy);

        ValidationResult suiteValidation = suiteValidationService.withScoreReferences(
                suiteValidationService.validateSuite(normalized, null, datasetSchema), testSuite, Set.of());
        testSuite.setValid(suiteValidation.isValid());
        testSuite.setValidationWarnings(warningsSerializer.serializeWarnings(suiteValidation.getWarnings()));

        try {
            TestSuite saved = testSuiteRepository.save(testSuite);
            return testSuiteMapper.toDto(saved);
        } catch (DataIntegrityViolationException ex) {
            UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                    ex, "A test suite with name '" + testSuite.getName() + "' already exists", testSuite.getName());
            throw ex;
        }
    }

    @Transactional("metaTransactionManager")
    public TestSuiteResponseDto update(UUID id, TestSuiteRequestDto testSuiteRequestDto, Long expectedVersion) {
        log.info("Updating TestSuite with id: {}", id);

        TestSuite existing = testSuiteRepository
                .findById(id)
                .orElseThrow(() -> new EntityNotFoundException("TestSuite not found with id: " + id));

        if (expectedVersion != null && !expectedVersion.equals(existing.getVersion())) {
            throw new VersionConflictException(
                    "TestSuite version conflict: expected " + expectedVersion + " but current is "
                            + existing.getVersion(),
                    id,
                    expectedVersion);
        }

        validateSuiteTypeChangeAllowed(existing, testSuiteRequestDto);
        validatePrivateRebindNotForbidden(existing.getDatasetId(), testSuiteRequestDto.getDatasetId());
        validateTargetPrivateDatasetFree(existing.getDatasetId(), testSuiteRequestDto.getDatasetId());
        testSuiteRequestValidator.validateSuiteTypeFields(testSuiteRequestDto);
        testSuiteRequestValidator.validateTestSuiteSchemas(testSuiteRequestDto);
        testSuiteRequestValidator.validateTemplateLimits(testSuiteRequestDto);
        testSuiteRequestValidator.validateTestCaseOverallScore(testSuiteRequestDto);
        // Resolves through DatasetSchemaProvider which throws EntityNotFoundException on miss.
        // When the suite is unbound (or being unbound) the schema is empty — no provider call.
        List<FieldDefinitionDto> datasetSchema = testSuiteRequestDto.getDatasetId() != null
                ? datasetSchemaProvider.getSchema(testSuiteRequestDto.getDatasetId())
                : List.of();
        TestSuiteRequestDto normalized = normalizeRequest(testSuiteRequestDto);
        validateTestCaseFilter(testSuiteRequestDto.getDatasetId(), normalized.getTestCaseFilter());

        boolean tsmdResponseColumnsChanged = isResponseColumnsChanged(existing, normalized);
        testSuiteMapper.update(existing, normalized);
        if (normalized.getCreatedBy() != null) {
            existing.setCreatedBy(normalized.getCreatedBy());
        }

        ValidationResult suiteValidation = suiteValidationService.withScoreReferences(
                suiteValidationService.validateSuite(normalized, id, datasetSchema),
                existing,
                testSuiteMetricDefinitionService.findNamesByTestSuiteId(id));
        existing.setValid(suiteValidation.isValid());
        existing.setValidationWarnings(warningsSerializer.serializeWarnings(suiteValidation.getWarnings()));

        try {
            TestSuite updated = testSuiteRepository.save(existing);
            // TSMD bindings reference both the dataset's testCaseSchema and the suite's responseColumns.
            // testCaseSchema-side changes are revalidated by DatasetService (Phase 2 of the dataset revalidation task).
            // responseColumns are suite-owned, so suite update is responsible for kicking off TSMD revalidation when
            // they change.
            if (tsmdResponseColumnsChanged) {
                String datasetSchemaJson = jsonbMapper.mapFieldDefinitions(datasetSchema);
                testSuiteMetricDefinitionService.revalidateAllForSuite(
                        id, datasetSchemaJson, responseColumnUnionResolver.unionJson(updated));
            }
            return testSuiteMapper.toDto(updated);
        } catch (DataIntegrityViolationException ex) {
            UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                    ex, "A test suite with name '" + existing.getName() + "' already exists", existing.getName());
            throw ex;
        } catch (OptimisticLockException ex) {
            throw new VersionConflictException(ex.getMessage(), id, expectedVersion);
        }
    }

    public TestSuiteDeleteResponseDto delete(UUID id) {
        log.info("Deleting TestSuite with id: {}", id);

        // Best-effort removal of the suite's schedules from the scheduler BEFORE the transaction, so that a failed
        // scheduler delete keeps the link row (there is no FK cascade). Failures are logged and never block the suite
        // deletion.
        scheduleCleanupService.deleteAllForSuite(id);

        UUID cascadedPrivateDatasetId;
        TransactionTemplate txTemplate = new TransactionTemplate(metaTransactionManager);
        cascadedPrivateDatasetId = txTemplate.execute(status -> {
            TestSuite suite = testSuiteRepository
                    .findById(id)
                    .orElseThrow(() -> new EntityNotFoundException("TestSuite not found with id: " + id));
            // Capture the bound dataset's visibility BEFORE deleting the suite, so we can
            // cascade-delete a PRIVATE dataset in the same transaction. For PUBLIC-bound or
            // unbound suites the dataset is preserved (existing behavior).
            UUID boundDatasetId = suite.getDatasetId();
            DatasetVisibility boundVisibility = null;
            if (boundDatasetId != null) {
                boundVisibility =
                        datasetQueryService.getVisibility(boundDatasetId).orElse(null);
            }
            // Tombstone all runs owned by this suite in analytics before the meta-level cascade delete
            testSuiteRunService.tombstoneAllRunsForSuite(id);
            testSuiteRepository.deleteById(id);
            if (boundVisibility == DatasetVisibility.PRIVATE) {
                // Test cases cascade via the dataset FK. The suite's runs and their snapshots
                // were already cascade-removed via the V1.6 test_suite_runs FK ON DELETE CASCADE.
                testSuiteRepository.unbindAllByDatasetId(boundDatasetId);
                datasetCascadeService.deleteById(boundDatasetId);
                return boundDatasetId;
            }
            return null;
        });

        // After transaction commits, best-effort DIAL file cleanup (keyed by suiteId; unchanged).
        fileService.deleteAllBySuiteId(id);
        if (cascadedPrivateDatasetId != null) {
            fileService.deleteAllByDatasetId(cascadedPrivateDatasetId);
        }

        return TestSuiteDeleteResponseDto.builder().deleted(true).build();
    }

    /**
     * Sets the suite's {@code datasetId} to the supplied value, guarded by the PRIVATE-rebind rule.
     * Used by {@code DatasetService.create} to atomically bind a freshly-created PRIVATE dataset
     * to its target suite within the same transaction. A freshly created PRIVATE dataset has no
     * other binding, so the {@code tg_test_suites_private_binding_guard} trigger cannot fire here;
     * the app-level pre-check for "already bound elsewhere" lives on the create/update paths.
     */
    @Transactional("metaTransactionManager")
    public TestSuiteResponseDto bindDataset(UUID suiteId, UUID datasetId) {
        TestSuite suite = testSuiteRepository
                .findById(suiteId)
                .orElseThrow(() -> new EntityNotFoundException("TestSuite not found with id: " + suiteId));
        validatePrivateRebindNotForbidden(suite.getDatasetId(), datasetId);
        suite.setDatasetId(datasetId);
        return testSuiteMapper.toDto(testSuiteRepository.save(suite));
    }

    /**
     * Returns every suite whose {@code dataset_id} equals the supplied id.
     * Used by {@code DatasetService.delete} for the 409 pre-check on PUBLIC datasets.
     */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<TestSuiteResponseDto> getReferencingDataset(UUID datasetId) {
        return testSuiteRepository.findSuitesReferencingDataset(datasetId).stream()
                .map(testSuiteMapper::toDto)
                .toList();
    }

    /**
     * Returns a lightweight {@code {id, name, description}} summary for every suite bound to the
     * given dataset. Backed by a selective-column projection so the suite's large JSONB columns are
     * not fetched. Used by the dataset → dependent-suites listing endpoint.
     */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public List<DatasetDependentSuiteDto> getDependentSuiteSummaries(UUID datasetId) {
        return testSuiteRepository.findSuiteSummariesReferencingDataset(datasetId).stream()
                .map(summary -> DatasetDependentSuiteDto.builder()
                        .id(summary.id())
                        .name(summary.name())
                        .description(summary.description())
                        .build())
                .toList();
    }

    /**
     * Detaches every suite currently bound to the given dataset by setting
     * {@code test_suites.dataset_id = NULL}. Returns the number of suites unbound.
     * Used by {@code DatasetService.delete} on the PRIVATE-dataset path so {@code DatasetService}
     * does not need to reach into {@link TestSuiteRepository} directly.
     */
    @Transactional("metaTransactionManager")
    public int unbindAllFromDataset(UUID datasetId) {
        return testSuiteRepository.unbindAllByDatasetId(datasetId);
    }

    /**
     * Counts suites currently bound to the given dataset. Used by
     * {@code DatasetService.transitionVisibility} to validate the PUBLIC→PRIVATE precondition
     * (exactly 1 bound suite) under the dataset row lock; the read participates in the
     * caller's transaction via REQUIRED propagation, so the lock semantics are preserved.
     */
    @Transactional(value = "metaTransactionManager", readOnly = true)
    public long countReferencingDataset(UUID datasetId) {
        return testSuiteRepository.countByDatasetId(datasetId);
    }

    /**
     * Forks the suite's bound PUBLIC dataset into a new PRIVATE clone and rebinds the suite to it.
     * Pre-TX: copies DIAL files for the new dataset folder.
     * In-TX: clones the dataset row + test cases, rebinds suite.
     * On failure: best-effort cleanup of any copied files.
     */
    public TestSuiteResponseDto detachDataset(UUID suiteId, DatasetDetachRequestDto dto, Jwt jwt) {
        log.info("Detaching dataset from suite {}", suiteId);
        TestSuite suite = testSuiteRepository
                .findById(suiteId)
                .orElseThrow(() -> new EntityNotFoundException("TestSuite not found with id: " + suiteId));

        UUID sourceDatasetId = suite.getDatasetId();
        if (sourceDatasetId == null) {
            throw new DatasetVisibilityRuleException(
                    DatasetVisibilityErrorCode.SUITE_HAS_NO_DATASET,
                    "Suite " + suiteId + " has no bound dataset to detach from");
        }

        Dataset source = datasetQueryService
                .findById(sourceDatasetId)
                .orElseThrow(() -> new EntityNotFoundException("Dataset not found with id: " + sourceDatasetId));

        if (source.getVisibility() != DatasetVisibility.PUBLIC) {
            throw new DatasetVisibilityRuleException(
                    DatasetVisibilityErrorCode.PRIVATE_DATASET_REBIND_FORBIDDEN,
                    "Suite " + suiteId + " is already bound to a PRIVATE dataset — no detach needed");
        }

        final UUID newDatasetId = UUID.randomUUID();
        final long timestamp = clock.millis();

        datasetCloneService.copyDatasetFiles(sourceDatasetId, newDatasetId);
        boolean txSucceeded = false;
        try {
            TransactionTemplate txTemplate = new TransactionTemplate(metaTransactionManager);
            boolean timestampBound = false;
            if (!TransactionSynchronizationManager.hasResource(TRANSACTION_TIMESTAMP_KEY)) {
                TransactionSynchronizationManager.bindResource(TRANSACTION_TIMESTAMP_KEY, timestamp);
                timestampBound = true;
            }
            try {
                txTemplate.execute(status -> {
                    performDetachTransaction(source, newDatasetId, dto, suiteId, suite, timestamp, jwt);
                    return null;
                });
            } catch (DataIntegrityViolationException ex) {
                UniqueConstraintViolationDetector.rethrowIfUniqueViolation(
                        ex, "A dataset with name '" + dto.getName() + "' already exists", dto.getName());
                throw ex;
            } finally {
                if (timestampBound) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(TRANSACTION_TIMESTAMP_KEY);
                }
            }
            txSucceeded = true;
        } finally {
            if (!txSucceeded) {
                fileService.deleteAllByDatasetId(newDatasetId);
            }
        }

        return testSuiteMapper.toDto(suite);
    }

    private void performDetachTransaction(
            Dataset source,
            UUID newDatasetId,
            DatasetDetachRequestDto dto,
            UUID suiteId,
            TestSuite suite,
            long timestamp,
            Jwt jwt) {
        final String resolvedName =
                dto.getName() != null ? dto.getName() : datasetCloneService.deriveCloneName(source.getName());
        final String createdBy = authorResolver.getCreatedBy(jwt);
        datasetCloneService.cloneRowAndTestCases(
                source,
                newDatasetId,
                resolvedName,
                source.getDescription(),
                createdBy,
                timestamp,
                DatasetVisibility.PRIVATE);
        testSuiteRepository.updateDatasetId(suiteId, newDatasetId, timestamp);
        suite.setDatasetId(newDatasetId);
        // Mirror the version/timestamp bump applied by updateDatasetId so the returned
        // DTO reflects the persisted row (the in-memory copy is what we map back).
        suite.setVersion(suite.getVersion() == null ? 1L : suite.getVersion() + 1L);
        suite.setUpdatedAt(timestamp);
    }

    /**
     * Rejects binding to a PRIVATE dataset that is already bound to another suite, mirroring the
     * {@code tg_test_suites_private_binding_guard} DB trigger predicate. Without this app-level
     * pre-check the trigger's {@code P0001} would surface as a raw SQL error (GH #22); the trigger
     * remains the backstop for the concurrent-binding race.
     */
    private void validateTargetPrivateDatasetFree(UUID currentDatasetId, UUID requestedDatasetId) {
        if (requestedDatasetId == null || Objects.equals(currentDatasetId, requestedDatasetId)) {
            return;
        }
        DatasetVisibility requestedVisibility =
                datasetQueryService.getVisibility(requestedDatasetId).orElse(null);
        if (requestedVisibility != DatasetVisibility.PRIVATE) {
            return;
        }
        if (testSuiteRepository.countByDatasetId(requestedDatasetId) > 0) {
            throw new DatasetVisibilityRuleException(
                    DatasetVisibilityErrorCode.PRIVATE_DATASET_ALREADY_BOUND,
                    DatasetVisibilityRuleException.PRIVATE_DATASET_ALREADY_BOUND_MESSAGE);
        }
    }

    /**
     * Rejects rebinding when the suite is currently bound to a PRIVATE dataset and the requested
     * {@code datasetId} differs (including {@code null}). The user must explicitly
     * {@code DELETE /datasets/{id}} the PRIVATE dataset first; rebinding silently would imply
     * destructive data loss as a side effect of an update.
     */
    private void validatePrivateRebindNotForbidden(UUID currentDatasetId, UUID requestedDatasetId) {
        if (currentDatasetId == null || Objects.equals(currentDatasetId, requestedDatasetId)) {
            return;
        }
        DatasetVisibility currentVisibility =
                datasetQueryService.getVisibility(currentDatasetId).orElse(null);
        if (currentVisibility == DatasetVisibility.PRIVATE) {
            throw new DatasetVisibilityRuleException(
                    DatasetVisibilityErrorCode.PRIVATE_DATASET_REBIND_FORBIDDEN,
                    "Cannot change datasetId of a suite bound to a PRIVATE dataset. "
                            + "DELETE the PRIVATE dataset first (which unbinds the suite), then PATCH the suite.");
        }
    }

    /**
     * Rejects a suiteType change unless both types are HTTP suites (DEPLOYMENT {@code <->} ROUTE), which share the
     * same configuration shape and differ only in the target reference. MCP_TOOL suites stay immutable.
     */
    private void validateSuiteTypeChangeAllowed(TestSuite existing, TestSuiteRequestDto dto) {
        SuiteType existingType = existing.getSuiteType();
        SuiteType requestType = dto.getSuiteType();
        if (existingType != requestType && !(existingType.isHttp() && requestType.isHttp())) {
            throw new ValidationException("Suite type cannot be changed. Current: " + existingType.getValue()
                    + ", requested: " + requestType.getValue());
        }
    }

    /**
     * Validates a suite's {@code testCaseFilter} at write time against the bound dataset's test-case
     * schema. A null filter is a no-op. A non-null filter on an unbound suite ({@code datasetId == null})
     * is rejected because it can be neither validated nor applied. Otherwise the filter is translated
     * against the dataset's typed bindings via {@link QueryDslRunnableTestCaseSelector#validateFilter}, which
     * throws {@link ValidationException} (→ HTTP 400) on an unknown field, type error, or malformed filter.
     */
    private void validateTestCaseFilter(UUID datasetId, Map<String, Object> testCaseFilter) {
        if (testCaseFilter == null) {
            return;
        }
        if (datasetId == null) {
            throw new ValidationException(
                    "testCaseFilter requires the suite to be bound to a dataset (datasetId must be set)");
        }
        runnableTestCaseSelector.validateFilter(datasetId, jsonbMapper.mapTestCaseFilter(testCaseFilter));
    }

    private TestSuiteRequestDto normalizeRequest(TestSuiteRequestDto dto) {
        if (dto.getInputBindings() == null) {
            dto.setInputBindings(List.of());
        }
        if (dto.getResponseColumns() == null) {
            dto.setResponseColumns(List.of());
        } else {
            defaultColumnTypes(dto.getResponseColumns());
        }
        dto.setEndpointRef(endpointSchemaRefResolver.resolve(dto.getEndpointRef()));

        if (dto.getAdditionalRequests() == null) {
            dto.setAdditionalRequests(List.of());
        } else {
            for (RequestDefinitionDto request : dto.getAdditionalRequests()) {
                if (request != null) {
                    defaultColumnTypes(request.getResponseColumns());
                    request.setEndpointRef(endpointSchemaRefResolver.resolve(request.getEndpointRef()));
                }
            }
        }
        return dto;
    }

    /**
     * Defaults an omitted {@code type} to {@link SchemaFieldType#STRING} on every column of the given
     * list. Shared by request #0's {@code responseColumns} and each additional request's, so the
     * default applies uniformly across the whole chain.
     */
    private void defaultColumnTypes(List<ResponseColumnDefinitionDto> columns) {
        if (columns == null) {
            return;
        }
        for (ResponseColumnDefinitionDto col : columns) {
            if (col != null && col.getType() == null) {
                col.setType(SchemaFieldType.STRING);
            }
        }
    }

    /**
     * Detects whether the suite's chain-wide response-column union changed. TSMD bindings reference
     * both the dataset-owned testCaseSchema and the suite-owned response columns (request #0's
     * {@code responseColumns} plus every additional request's); when only those change here at the
     * suite level, TSMD revalidation must be kicked off explicitly because the dataset-side
     * revalidation flow only fires on testCaseSchema diffs.
     *
     * <p>Compared as two independent diffs: request #0's {@code responseColumns} JSON (semantic,
     * ignores key order) OR the ordered {@code (name, type)} projection of {@code additional_requests}
     * — so a non-column edit to an additional request (e.g. its {@code urlTemplate}) does not trigger
     * revalidation. Must be called BEFORE mapper.update() mutates existing.
     */
    private boolean isResponseColumnsChanged(TestSuite existing, TestSuiteRequestDto normalized) {
        TestSuite temp = new TestSuite();
        temp.setResponseColumns(existing.getResponseColumns());
        temp.setAdditionalRequests(existing.getAdditionalRequests());
        testSuiteMapper.update(temp, normalized);
        if (!jsonEquals(existing.getResponseColumns(), temp.getResponseColumns())) {
            return true;
        }
        return !projectAdditionalRequestColumns(existing.getAdditionalRequests())
                .equals(projectAdditionalRequestColumns(temp.getAdditionalRequests()));
    }

    /**
     * Extracts the ordered {@code (name, type)} pairs of every additional request's
     * {@code responseColumns}, flattened across the chain in request order. Used by
     * {@link #isResponseColumnsChanged} to ignore non-column edits (e.g. {@code urlTemplate}) to an
     * additional request.
     */
    private List<Map<String, Object>> projectAdditionalRequestColumns(String additionalRequestsJson) {
        List<RequestDefinitionDto> requests = jsonbMapper.mapAdditionalRequests(additionalRequestsJson);
        List<Map<String, Object>> projection = new ArrayList<>();
        for (RequestDefinitionDto request : requests) {
            if (request == null || request.getResponseColumns() == null) {
                continue;
            }
            for (ResponseColumnDefinitionDto col : request.getResponseColumns()) {
                if (col == null) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", col.getName());
                entry.put("type", col.getType());
                projection.add(entry);
            }
        }
        return projection;
    }

    private boolean jsonEquals(String a, String b) {
        if (a == null || a.isBlank()) {
            return b == null || b.isBlank();
        }
        if (b == null || b.isBlank()) {
            return false;
        }
        try {
            JsonNode nodeA = objectMapper.readTree(a);
            JsonNode nodeB = objectMapper.readTree(b);
            return nodeA.equals(nodeB);
        } catch (JacksonException e) {
            return false;
        }
    }
}
