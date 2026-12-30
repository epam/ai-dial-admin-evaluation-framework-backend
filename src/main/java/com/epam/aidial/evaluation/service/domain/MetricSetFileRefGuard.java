package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Keeps suite-scoped file references ({@code @ef/suites/{suiteId}/...}) out of places where the owning suite's
 * lifecycle no longer covers them. Suite files are deleted with their suite, so a metric shared through a PUBLIC set,
 * or copied into another suite, must not depend on one suite's files: it would silently break for everyone else
 * once that suite is deleted. Suite clone is not affected: it copies the files and rewrites the references.
 *
 * <p>All checks throw {@link MetricSetRuleException} with
 * {@link MetricSetErrorCode#SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET} (HTTP 409), naming the metrics.
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricSetFileRefGuard {

    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;
    private final FileRefValidator fileRefValidator;

    /** Writing a metric into a PUBLIC set: its bindings must not reference any suite's files. */
    public void assertShareable(String metricName, String configBindingsJson, String inputBindingsJson) {
        if (!referencedSuiteIds(configBindingsJson, inputBindingsJson).isEmpty()) {
            throw violation(List.of(metricName), "a PUBLIC metric set is shared by many suites");
        }
    }

    /** Publishing a set, or copying it as a new PUBLIC set: none of its metrics may reference a suite's files. */
    public void assertSetShareable(UUID metricSetId) {
        final List<String> offending = offendingMetrics(metricSetId, suiteIds -> !suiteIds.isEmpty());
        if (!offending.isEmpty()) {
            throw violation(offending, "a PUBLIC metric set is shared by many suites");
        }
    }

    /**
     * Copying a set's metrics into {@code targetSuiteId}'s private set (set clone with {@code bindToSuiteId},
     * detach): references to the target suite's own files are fine, references to any other suite's are not.
     */
    public void assertSetCopyableInto(UUID metricSetId, UUID targetSuiteId) {
        final String target = targetSuiteId.toString();
        final List<String> offending =
                offendingMetrics(metricSetId, suiteIds -> suiteIds.stream().anyMatch(id -> !id.equals(target)));
        if (!offending.isEmpty()) {
            throw violation(offending, "the copy would depend on another test suite's files");
        }
    }

    private List<String> offendingMetrics(UUID metricSetId, Predicate<Set<String>> isOffending) {
        return metricDefinitionRepository
                .findBindingsContaining(metricSetId, fileRefValidator.suiteRefPrefix())
                .stream()
                .filter(tsmd -> isOffending.test(referencedSuiteIds(tsmd.getConfigBindings(), tsmd.getInputBindings())))
                .map(TestSuiteMetricDefinition::getName)
                .toList();
    }

    private Set<String> referencedSuiteIds(String configBindingsJson, String inputBindingsJson) {
        final Set<String> ids = new LinkedHashSet<>(fileRefValidator.findReferencedSuiteIds(configBindingsJson));
        ids.addAll(fileRefValidator.findReferencedSuiteIds(inputBindingsJson));
        return ids;
    }

    private MetricSetRuleException violation(Collection<String> metricNames, String reason) {
        final String names = metricNames.stream().map(n -> "'" + n + "'").collect(Collectors.joining(", "));
        return new MetricSetRuleException(
                MetricSetErrorCode.SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET,
                "Metric definition(s) " + names + " reference test-suite files (" + fileRefValidator.suiteRefPrefix()
                        + "...), but " + reason + ". Use a public/ file reference, or upload the file to the"
                        + " test suite that owns the metric.");
    }
}
