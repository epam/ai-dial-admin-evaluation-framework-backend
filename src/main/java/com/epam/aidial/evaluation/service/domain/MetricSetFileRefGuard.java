package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Keeps EF-managed file references ({@code @ef/suites/{suiteId}/...}, {@code @ef/datasets/{datasetId}/...}) out of
 * places where their owner's lifecycle does not cover them. Suite files are deleted with their suite and dataset files
 * with their dataset (a PRIVATE dataset goes with its suite; a PUBLIC one is protected only by the suites bound to it,
 * not by metrics referencing its files). So a metric shared through a PUBLIC set, or copied into another suite, must
 * not depend on them: it would silently break for everyone else once the owner is deleted. {@code public/...}
 * references are not managed by EF and stay allowed. Suite clone is not affected: it copies the suite's files and
 * rewrites the references.
 *
 * <p>All checks throw {@link MetricSetRuleException} with
 * {@link MetricSetErrorCode#FILE_REFERENCE_IN_SHARED_METRIC_SET} (HTTP 409), naming the metrics.
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricSetFileRefGuard {

    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;
    private final FileRefValidator fileRefValidator;

    /** Writing a metric into a PUBLIC set: its bindings must not reference any EF-managed file. */
    public void assertShareable(String metricName, String configBindingsJson, String inputBindingsJson) {
        if (referencesAnyManagedFile(configBindingsJson) || referencesAnyManagedFile(inputBindingsJson)) {
            throw violation(List.of(metricName), "a PUBLIC metric set is shared by many suites");
        }
    }

    /** Publishing a set, or copying it as a new PUBLIC set: none of its metrics may reference an EF-managed file. */
    public void assertSetShareable(UUID metricSetId) {
        final List<String> offending = offendingMetrics(
                metricSetId,
                tsmd -> referencesAnyManagedFile(tsmd.getConfigBindings())
                        || referencesAnyManagedFile(tsmd.getInputBindings()));
        if (!offending.isEmpty()) {
            throw violation(offending, "a PUBLIC metric set is shared by many suites");
        }
    }

    /**
     * Copying a set's metrics into {@code targetSuiteId}'s private set (set clone with {@code bindToSuiteId},
     * detach): references to the target suite's own files are fine; references to another suite's files or to any
     * dataset's files are not.
     */
    public void assertSetCopyableInto(UUID metricSetId, UUID targetSuiteId) {
        final String target = targetSuiteId.toString();
        final List<String> offending = offendingMetrics(
                metricSetId,
                tsmd -> referencesForeignFile(tsmd.getConfigBindings(), target)
                        || referencesForeignFile(tsmd.getInputBindings(), target));
        if (!offending.isEmpty()) {
            throw violation(offending, "the copy would depend on files another suite or a dataset owns");
        }
    }

    private List<String> offendingMetrics(UUID metricSetId, Predicate<TestSuiteMetricDefinition> isOffending) {
        return metricDefinitionRepository.findBindingsContaining(metricSetId, fileRefValidator.efRefPrefix()).stream()
                .filter(isOffending)
                .map(TestSuiteMetricDefinition::getName)
                .toList();
    }

    private boolean referencesAnyManagedFile(String bindingsJson) {
        return !fileRefValidator.findReferencedSuiteIds(bindingsJson).isEmpty()
                || !fileRefValidator.findReferencedDatasetIds(bindingsJson).isEmpty();
    }

    private boolean referencesForeignFile(String bindingsJson, String targetSuiteId) {
        return !fileRefValidator.findReferencedDatasetIds(bindingsJson).isEmpty()
                || fileRefValidator.findReferencedSuiteIds(bindingsJson).stream()
                        .anyMatch(id -> !id.equals(targetSuiteId));
    }

    private MetricSetRuleException violation(Collection<String> metricNames, String reason) {
        final String names = metricNames.stream().map(n -> "'" + n + "'").collect(Collectors.joining(", "));
        return new MetricSetRuleException(
                MetricSetErrorCode.FILE_REFERENCE_IN_SHARED_METRIC_SET,
                "Metric definition(s) " + names + " reference EF-managed files (" + fileRefValidator.efRefPrefix()
                        + "...), but " + reason + ". Use a public/ file reference, or upload the file to the"
                        + " test suite that owns the metric.");
    }
}
