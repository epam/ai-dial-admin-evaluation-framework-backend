package com.epam.aidial.evaluation.service.domain.dto;

/**
 * Result of a metric definition write in a Metric Set: the written definition and the set's {@code version} after
 * the write (every metric write bumps it), returned to clients as the {@code ETag} for their next {@code If-Match}.
 */
public record MetricDefinitionWriteResult(
        TestSuiteMetricDefinitionResponseDto metricDefinition, long metricSetVersion) {}
