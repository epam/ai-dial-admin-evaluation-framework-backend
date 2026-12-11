package com.epam.aidial.evaluation.service.domain.exception;

import lombok.Getter;

/** A Metric Set business rule was violated; {@link #getErrorCode()} selects the HTTP mapping in the web layer. */
@Getter
public class MetricSetRuleException extends RuntimeException {

    /**
     * User-facing text for {@link MetricSetErrorCode#PRIVATE_METRIC_SET_ALREADY_ATTACHED}, shared with the web
     * layer, which reports the same rule when the DB trigger wins a concurrent-attach race.
     */
    public static final String PRIVATE_METRIC_SET_ALREADY_ATTACHED_MESSAGE =
            "The selected metric set is private and already belongs to another test suite. "
                    + "A private metric set can be attached to a single test suite only.";

    /** User-facing text for {@link MetricSetErrorCode#SUITE_ALREADY_HAS_PRIVATE_METRIC_SET}, same purpose. */
    public static final String SUITE_ALREADY_HAS_PRIVATE_METRIC_SET_MESSAGE =
            "The test suite already has a private metric set. A test suite can have at most one private metric set.";

    private final MetricSetErrorCode errorCode;

    public MetricSetRuleException(MetricSetErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }
}
