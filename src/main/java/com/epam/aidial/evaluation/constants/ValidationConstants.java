package com.epam.aidial.evaluation.constants;

/**
 * Non-configurable validation limits (list params, field sizes).
 */
public final class ValidationConstants {

    /** Maximum number of filter parameters on list endpoints. */
    public static final int MAX_LIST_FILTER_PARAMS = 32;
    /** Maximum number of sort parameters on list endpoints. */
    public static final int MAX_LIST_SORT_PARAMS = 32;
    /** Maximum number of fact fields in test cases definition. */
    public static final int MAX_FACT_FIELDS = 128;
    /** Maximum length of a dataset name. Matches the {@code datasets.name VARCHAR(263)} column. */
    public static final int MAX_DATASET_NAME_LENGTH = 263;
    /** Maximum length of a Metric Set name. Matches the {@code metric_sets.name VARCHAR(255)} column. */
    public static final int MAX_METRIC_SET_NAME_LENGTH = 255;
    /** Maximum number of PUBLIC Metric Sets one suite may have attached (its single PRIVATE set is not counted). */
    public static final int MAX_ATTACHED_PUBLIC_METRIC_SETS = 20;
    /** Maximum number of columns in an EvalSummary CSV export request and in the planner's derived manifest. */
    public static final int MAX_EXPORT_COLUMNS = 512;
    /** Maximum number of run ids in a batch run-costs request. Matches {@code pagination.max-size}. */
    public static final int MAX_BATCH_RUN_IDS = 1000;

    /** Maximum number of deployment ids in a total-cost request body. */
    public static final int MAX_COST_DEPLOYMENT_IDS = 1000;

    /** Maximum number of distinct suite ids in a suite pass-rate summary request. */
    public static final int MAX_BATCH_SUITE_IDS = 100;

    /** Minimum allowed value for {@code TestSuiteRequestDto.overallScoreThreshold} (inclusive). */
    public static final String MIN_OVERALL_SCORE_THRESHOLD = "0.0";

    /** Maximum allowed value for {@code TestSuiteRequestDto.overallScoreThreshold} (inclusive). */
    public static final String MAX_OVERALL_SCORE_THRESHOLD = "1.0";

    /** Message paired with {@link #MIN_OVERALL_SCORE_THRESHOLD} / {@link #MAX_OVERALL_SCORE_THRESHOLD}. */
    public static final String OVERALL_SCORE_THRESHOLD_RANGE_MESSAGE =
            "overallScoreThreshold must be between 0.0 and 1.0";

    private ValidationConstants() {}
}
