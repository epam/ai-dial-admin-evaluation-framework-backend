package com.epam.aidial.evaluation.data.db.analytics.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RunCreatedRangeTest {

    @Test
    @DisplayName("a range without bounds is unbounded")
    void noneIsUnbounded() {
        assertThat(RunCreatedRange.none().isUnbounded()).isTrue();
        assertThat(new RunCreatedRange(null, null).isUnbounded()).isTrue();
    }

    @Test
    @DisplayName("a range with either bound is bounded")
    void anyBoundMakesItBounded() {
        assertThat(new RunCreatedRange(1L, null).isUnbounded()).isFalse();
        assertThat(new RunCreatedRange(null, 2L).isUnbounded()).isFalse();
        assertThat(new RunCreatedRange(1L, 2L).isUnbounded()).isFalse();
    }
}
