package com.epam.aidial.evaluation.query.service.metricscore;

import com.epam.aidial.evaluation.constants.EvalSummaryExportColumnConstants;
import com.epam.aidial.evaluation.constants.MetricScoreConstants;
import com.epam.aidial.evaluation.query.model.Expr;
import com.epam.aidial.evaluation.query.model.FieldExpr;
import com.epam.aidial.evaluation.query.model.FnExpr;
import com.epam.aidial.evaluation.query.model.StructuredQuery;
import com.epam.aidial.evaluation.query.model.ValueExpr;
import com.epam.aidial.evaluation.query.model.ValueType;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.overallscore.CustomFunction;
import com.epam.aidial.evaluation.runner.dto.overallscore.Mean;
import com.epam.aidial.evaluation.runner.dto.overallscore.OverallScoreDefinition;
import com.epam.aidial.evaluation.runner.dto.overallscore.WeightedMean;
import com.epam.aidial.evaluation.runner.dto.overallscore.WeightedMetric;
import com.epam.aidial.evaluation.runner.model.MetricScoreAggregation;
import java.math.BigDecimal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Resolves a suite's typed {@link OverallScoreDefinition} into a run/computation-scoped
 * {@link StructuredQuery}, composing from the DSL's {@code add}/{@code multiply}/{@code divide}/
 * {@code avg} functions — the composition is purely an implementation detail here, never exposed to a
 * caller as a dedicated DSL function.
 *
 * <ul>
 *   <li>{@link Mean}/{@link WeightedMean} — built directly against the {@code test_case_metric_scores}
 *       entity (see {@code test-case-metric-score-aggregation}), since we author these queries ourselves
 *       and always know exactly which table/fields to target: no need to build against
 *       {@code eval_summaries} and retarget afterward. {@link Mean} composes
 *       {@code divide(add(coalesce(avg(metric_scores::k1::avg), 0), ...), nullif(add(present(k1), ...), 0))}
 *       over the run's currently discovered metric keys (not anything persisted on the definition itself);
 *       {@link WeightedMean} composes {@code divide(add(multiply(w1, coalesce(avg(metric_scores::k1::avg), 0)),
 *       ...), nullif(add(multiply(w1, present(k1)), ...), 0))} directly from the stored
 *       {@link WeightedMetric} list. {@code present(k)} is {@code coalesce(divide(count(F), nullif(count(F),
 *       0)), 0)}: {@code 1} when the metric has data in the grouped scope, else {@code 0}. A metric absent
 *       from the scope (a test case's, or, ungrouped, the run's aggregated data — e.g. skipped by its
 *       {@code condition}) is therefore left out of numerator <em>and</em> denominator, while a failed one
 *       (explicit null leaf, aggregated as a {@code 0} sample) is present and still counts as {@code 0}.
 *       When no metric has data the result is {@code NULL}. The same rule applies to the run-level
 *       {@code overall} and to the per-test-case score ({@code TestCaseScoreComputer}).
 *   <li>{@link CustomFunction} — the stored raw expression, converted to a {@link StructuredQuery}
 *       verbatim (the caller supplies the full query, including its own run-scoping filter), and executed
 *       against {@code eval_summaries} unchanged — an opaque, client-authored expression we don't control
 *       and don't retarget, an accepted out-of-scope weight-skew limitation. Unlike this variant,
 *       {@code BuiltInMetricStatistics} and {@code FilteredMetricScoreAggregator} were retargeted onto
 *       {@code test_case_metric_scores} and no longer carry it. NOT subject to the
 *       {@code mean}/{@code weighted_mean} null-to-zero coalescing.
 * </ul>
 */
@Slf4j
@Component
@LogExecution
@RequiredArgsConstructor
public class OverallScoreDefinitionResolver {

    private final BuiltInMetricStatistics builtInStatistics;
    private final ObjectMapper objectMapper;

    /**
     * Resolves {@code definition} into a {@link StructuredQuery}. {@code metricKeys} (only consumed by
     * {@link Mean}) are metric keys in {@code <tsmdName>.<outputField>} form (i.e. {@link
     * MetricField#metricName()}'s own format), not flattened {@code metric::} field names. Returns
     * {@code null} when a {@link CustomFunction}'s stored expression cannot be converted into a valid
     * query (logged, not thrown, so the run still completes).
     */
    public StructuredQuery resolve(
            OverallScoreDefinition definition, List<String> metricKeys, MetricScoreAggregation aggregation) {
        return switch (definition) {
            case Mean _ ->
                builtInStatistics.aggregateSelecting(
                        MetricScoreConstants.ENTITY_TEST_CASE_METRIC_SCORES, meanExpr(metricKeys, aggregation));
            case WeightedMean weightedMean ->
                builtInStatistics.aggregateSelecting(
                        MetricScoreConstants.ENTITY_TEST_CASE_METRIC_SCORES,
                        weightedMeanExpr(weightedMean, aggregation));
            case CustomFunction customFunction -> parseCustomFunction(customFunction);
        };
    }

    private Expr meanExpr(List<String> metricKeys, MetricScoreAggregation aggregation) {
        final List<Expr> avgTerms =
                metricKeys.stream().<Expr>map(key -> avg(key, aggregation)).toList();
        final List<Expr> presenceTerms =
                metricKeys.stream().<Expr>map(key -> present(key, aggregation)).toList();
        return new FnExpr(
                "divide",
                false,
                List.of(new FnExpr("add", false, avgTerms), nullIfZero(new FnExpr("add", false, presenceTerms))));
    }

    private Expr weightedMeanExpr(WeightedMean weightedMean, MetricScoreAggregation aggregation) {
        final List<Expr> weightedTerms = weightedMean.weights().stream()
                .map(metric -> (Expr) new FnExpr(
                        "multiply", false, List.of(decimal(metric.weight()), avg(metricKey(metric), aggregation))))
                .toList();
        final List<Expr> presentWeights = weightedMean.weights().stream()
                .map(metric -> (Expr) new FnExpr(
                        "multiply", false, List.of(decimal(metric.weight()), present(metricKey(metric), aggregation))))
                .toList();
        return new FnExpr(
                "divide",
                false,
                List.of(new FnExpr("add", false, weightedTerms), nullIfZero(new FnExpr("add", false, presentWeights))));
    }

    private StructuredQuery parseCustomFunction(CustomFunction customFunction) {
        try {
            return objectMapper.convertValue(customFunction.expression(), StructuredQuery.class);
        } catch (JacksonException e) {
            log.warn("Skipping metric score 'overall': unparseable custom_function expression: {}", e.getMessage(), e);
            return null;
        }
    }

    /** {@code avg(metric_scores::<metricKey>::<leaf>)} for the chosen aggregation, coalesced to {@code 0} when the key is absent. */
    private FnExpr avg(String metricKey, MetricScoreAggregation aggregation) {
        final FnExpr rawAvg = new FnExpr("avg", false, List.of(leafField(metricKey, aggregation)));
        return new FnExpr("coalesce", false, List.of(rawAvg, decimal(BigDecimal.ZERO)));
    }

    /**
     * {@code 1} when the metric has data in the grouped scope, {@code 0} when absent:
     * {@code coalesce(divide(count(F), nullif(count(F), 0)), 0)} ({@code count} ignores {@code NULL}).
     */
    private FnExpr present(String metricKey, MetricScoreAggregation aggregation) {
        final Expr count = new FnExpr("count", false, List.of(leafField(metricKey, aggregation)));
        final FnExpr ratio = new FnExpr("divide", false, List.of(count, nullIfZero(count)));
        return new FnExpr("coalesce", false, List.of(ratio, decimal(BigDecimal.ZERO)));
    }

    private static FnExpr nullIfZero(Expr expr) {
        return new FnExpr("nullif", false, List.of(expr, decimal(BigDecimal.ZERO)));
    }

    private static FieldExpr leafField(String metricKey, MetricScoreAggregation aggregation) {
        return new FieldExpr(MetricScoreConstants.FIELD_METRIC_SCORES
                + EvalSummaryExportColumnConstants.COLUMN_SEPARATOR
                + metricKey
                + EvalSummaryExportColumnConstants.COLUMN_SEPARATOR
                + aggregation.leaf());
    }

    private static String metricKey(WeightedMetric metric) {
        return metric.metricName() + "." + metric.outputField();
    }

    private static ValueExpr decimal(BigDecimal weight) {
        return new ValueExpr(ValueType.DECIMAL, weight.toPlainString());
    }
}
