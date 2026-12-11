package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningCode;
import com.epam.aidial.evaluation.runner.dto.ValidationWarningDto;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Finds out whether metrics of a Metric Set are referenced by the {@code overallScore} or
 * {@code testCaseOverallScore} (as {@code metric::<name>::<field>}) of a suite the set is attached to. Used to
 * reject removing or renaming such a metric on a shared set ({@code METRIC_SET_METRIC_IN_USE}).
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricSetUsageChecker {

    private final MetricSetRepository metricSetRepository;
    private final MetricSetSuiteProvider suiteProvider;
    private final ScoreReferenceValidator scoreReferenceValidator;

    /**
     * Throws when any of {@code goneNames} (exact, case-sensitive like the score references) is referenced by a
     * suite the set is attached to.
     *
     * @throws MetricSetRuleException {@code METRIC_SET_METRIC_IN_USE}, naming the metric and the affected suites
     */
    public void assertNotReferenced(UUID metricSetId, Collection<String> goneNames) {
        if (goneNames.isEmpty()) {
            return;
        }
        final Set<String> referencedGone = new LinkedHashSet<>();
        final List<String> affectedSuites = new ArrayList<>();
        for (MetricSetDependent dependent : metricSetRepository.findDependents(metricSetId)) {
            final Set<String> hits = referencedNames(suiteProvider.getSuite(dependent.getId()));
            hits.retainAll(goneNames);
            if (!hits.isEmpty()) {
                referencedGone.addAll(hits);
                affectedSuites.add(dependent.getName());
            }
        }
        if (!affectedSuites.isEmpty()) {
            throw new MetricSetRuleException(
                    MetricSetErrorCode.METRIC_SET_METRIC_IN_USE,
                    "Metric(s) " + String.join(", ", referencedGone)
                            + " are referenced by the overall score of test suite(s): "
                            + String.join(", ", affectedSuites));
        }
    }

    /**
     * Every metric name the suite's score settings reference. Validating against an empty name set makes every
     * reference unresolved, and the unresolved-reference warning carries the referenced name.
     */
    Set<String> referencedNames(TestSuite suite) {
        final Set<String> names = new LinkedHashSet<>();
        for (ValidationWarningDto warning : scoreReferenceValidator.validate(suite, Set.of())) {
            if (warning.getCode() == ValidationWarningCode.UNRESOLVED_REFERENCE && warning.getFieldName() != null) {
                names.add(warning.getFieldName());
            }
        }
        return names;
    }
}
