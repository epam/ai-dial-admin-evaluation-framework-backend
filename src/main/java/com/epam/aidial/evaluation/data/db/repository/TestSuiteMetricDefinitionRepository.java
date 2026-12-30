package com.epam.aidial.evaluation.data.db.repository;

import com.epam.aidial.evaluation.data.db.model.AggregatedMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.filter.FilterCondition;
import com.epam.aidial.evaluation.data.db.model.pagination.Page;
import com.epam.aidial.evaluation.data.db.model.pagination.PageRequest;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Metric definitions are owned by a Metric Set. Methods named {@code ...TestSuiteId} read the union over the
 * sets attached to the suite (via {@code test_suite_metric_sets}); methods named {@code ...MetricSetId} read one
 * set. A metric definition has no suite of its own: the suite a suite-scoped read was made through is context the
 * caller already holds.
 */
public interface TestSuiteMetricDefinitionRepository {

    TestSuiteMetricDefinition save(TestSuiteMetricDefinition entity);

    Optional<TestSuiteMetricDefinition> findById(UUID id);

    Optional<TestSuiteMetricDefinition> findByIdAndTestSuiteId(UUID id, UUID testSuiteId);

    Optional<TestSuiteMetricDefinition> findByIdAndMetricSetId(UUID id, UUID metricSetId);

    Optional<AggregatedMetricDefinition> findAggregatedByIdAndTestSuiteId(UUID id, UUID testSuiteId);

    List<AggregatedMetricDefinition> findAllAggregatedByTestSuiteId(UUID testSuiteId);

    /** Aggregated rows (with their declaration version schemas) for the given metric ids; unknown ids are absent. */
    List<AggregatedMetricDefinition> findAggregatedByIds(Collection<UUID> ids);

    /**
     * Enabled metrics across the suite's attached sets, whatever their stored validity. The stored
     * {@code is_valid} is not a reliable run filter: rows from before metric sets carry a suite-context verdict
     * that is no longer rewritten when the suite or dataset changes. Callers decide validity per suite (see
     * {@code TestSuiteMetricDefinitionService.findAllEnabledAndValidAggregatedByTestSuiteId}).
     */
    List<AggregatedMetricDefinition> findAllEnabledAggregatedByTestSuiteId(UUID testSuiteId);

    Page<TestSuiteMetricDefinition> findAll(
            UUID testSuiteId, PageRequest pageRequest, List<FilterCondition> filters, boolean includeTotalCount);

    Page<TestSuiteMetricDefinition> findAllByMetricSetId(
            UUID metricSetId, PageRequest pageRequest, List<FilterCondition> filters, boolean includeTotalCount);

    TestSuiteMetricDefinition update(TestSuiteMetricDefinition entity);

    void updateValidation(UUID id, boolean valid, String warningsJson);

    boolean deleteById(UUID id);

    long count(UUID testSuiteId);

    long countByMetricSetId(UUID metricSetId);

    /** Names of all metric definitions across the sets attached to the suite (any enabled/valid state). */
    Set<String> findNamesByTestSuiteId(UUID testSuiteId);

    /** Names of all metric definitions of the given sets (any enabled/valid state); empty input gives empty output. */
    Set<String> findNamesByMetricSetIds(Collection<UUID> metricSetIds);

    /** Metric names per set (any enabled/valid state); sets without metrics are absent from the map. */
    Map<UUID, Set<String>> findNamesGroupedByMetricSetIds(Collection<UUID> metricSetIds);

    /**
     * Batch-inserts all given TSMDs using JDBC batching (single round-trip).
     * Uses the supplied {@code timestamp} for {@code created_at_ms} and {@code updated_at_ms};
     * does NOT call {@link com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext}.
     */
    void batchInsert(List<TestSuiteMetricDefinition> tsmds, long timestamp);

    /**
     * Returns a batch of TSMDs across the suite's attached sets, ordered by {@code created_at_ms ASC, id ASC}.
     * Uses an INNER JOIN on {@code metric_declarations} to populate {@code metric_declaration_name}.
     * TSMDs referencing deleted metric declarations are silently excluded by the JOIN.
     */
    List<TestSuiteMetricDefinition> findBatchByTestSuiteId(UUID testSuiteId, int offset, int limit);

    /** Same as {@link #findBatchByTestSuiteId(UUID, int, int)} but for a single set. */
    List<TestSuiteMetricDefinition> findBatchByMetricSetId(UUID metricSetId, int offset, int limit);

    /**
     * Metric definitions of the set whose config or input bindings contain {@code fragment} as plain text, by name.
     * Only {@code name}, {@code configBindings} and {@code inputBindings} are populated.
     */
    List<TestSuiteMetricDefinition> findBindingsContaining(UUID metricSetId, String fragment);
}
