package com.epam.aidial.evaluation.data.db.analytics.model;

/**
 * Optional bounds on a run's creation timestamp in epoch milliseconds: {@code fromMs} inclusive, {@code toMs}
 * exclusive. A null bound is open; a range with neither bound is unbounded and selects every run.
 */
public record RunCreatedRange(Long fromMs, Long toMs) {

    private static final RunCreatedRange NONE = new RunCreatedRange(null, null);

    public RunCreatedRange {
        if (fromMs != null && toMs != null && fromMs >= toMs) {
            throw new IllegalArgumentException("'from' must be less than 'to' (from=" + fromMs + ", to=" + toMs + ")");
        }
    }

    public static RunCreatedRange none() {
        return NONE;
    }

    public boolean isUnbounded() {
        return fromMs == null && toMs == null;
    }
}
