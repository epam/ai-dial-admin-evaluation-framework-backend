package com.epam.aidial.evaluation.service.domain;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Enforces "a metric name is unique, ignoring case, across the sets attached to one suite". Within one set the
 * {@code uq_tsmd_set_name} index is the real constraint; across sets only the application can check, at three
 * points: attaching sets to a suite, writing (create/rename) a metric in a set against every suite the set is
 * attached to, and copying metrics into a suite (clone, detach, merge).
 *
 * <p>The checks are best-effort and take no locks: two concurrent writers can both pass and commit the same name
 * into one suite. {@link #findDuplicateNames} detects that state afterwards (flagged on read, refused at run
 * creation). Must be called inside a meta transaction.
 */
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricNameCollisionChecker {

    private final MetricSetRepository metricSetRepository;
    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    /**
     * Lower-cased metric names that exist in more than one set attached to the suite, ascending. Empty when the
     * suite's sets are collision free (the normal case; a concurrent write can still introduce one).
     */
    public List<String> findDuplicateNames(UUID testSuiteId) {
        final Set<UUID> attached = attachedSetIds(testSuiteId);
        if (attached.size() < 2) {
            return List.of();
        }
        return collidingNames(metricDefinitionRepository.findNamesGroupedByMetricSetIds(attached));
    }

    /**
     * Attach check: no two of the resulting sets may contain the same metric name (ignoring case).
     *
     * @throws MetricSetRuleException {@code METRIC_NAME_COLLISION}
     */
    public void assertNoCollisionAcross(UUID testSuiteId, Collection<UUID> resultingSetIds) {
        final List<String> colliding =
                collidingNames(metricDefinitionRepository.findNamesGroupedByMetricSetIds(resultingSetIds));
        if (!colliding.isEmpty()) {
            throw collision("Metric name(s) " + quoted(colliding)
                    + " exist in more than one of the metric sets attached to test suite " + testSuiteId);
        }
    }

    /**
     * Write check (create or rename): the name must not exist in any other set attached to a suite this set is
     * attached to. Names inside the set itself are covered by the unique index.
     *
     * @throws MetricSetRuleException {@code METRIC_NAME_COLLISION}, naming the metric and the affected suites
     */
    public void assertNameFreeForWrite(UUID metricSetId, String metricName) {
        final String wanted = lower(metricName);
        final List<String> affectedSuites = new ArrayList<>();
        for (MetricSetDependent suite : metricSetRepository.findDependents(metricSetId)) {
            final Set<UUID> otherSets = attachedSetIds(suite.getId());
            otherSets.remove(metricSetId);
            if (lowerNames(metricDefinitionRepository.findNamesByMetricSetIds(otherSets))
                    .contains(wanted)) {
                affectedSuites.add(suite.getName());
            }
        }
        if (!affectedSuites.isEmpty()) {
            throw collision("Metric name '" + metricName
                    + "' already exists in another metric set attached to test suite(s): "
                    + String.join(", ", affectedSuites));
        }
    }

    /**
     * Copy check (clone, detach, merge): none of the incoming names may exist in the sets already attached to the
     * suite, except {@code ignoredSetIds} (e.g. the set being replaced).
     *
     * @throws MetricSetRuleException {@code METRIC_NAME_COLLISION}
     */
    public void assertNamesFreeInSuite(
            UUID testSuiteId, Collection<String> incomingNames, Collection<UUID> ignoredSetIds) {
        final Set<UUID> attached = attachedSetIds(testSuiteId);
        attached.removeAll(ignoredSetIds);
        final Set<String> existing = lowerNames(metricDefinitionRepository.findNamesByMetricSetIds(attached));
        final List<String> colliding = incomingNames.stream()
                .filter(name -> existing.contains(lower(name)))
                .sorted()
                .toList();
        if (!colliding.isEmpty()) {
            throw collision("Metric name(s) " + quoted(colliding)
                    + " already exist in the metric sets attached to test suite " + testSuiteId);
        }
    }

    private static List<String> collidingNames(Map<UUID, Set<String>> namesBySet) {
        final Map<String, Set<UUID>> setsByName = new HashMap<>();
        namesBySet.forEach((setId, names) -> names.forEach(name ->
                setsByName.computeIfAbsent(lower(name), k -> new TreeSet<>()).add(setId)));
        return setsByName.entrySet().stream()
                .filter(e -> e.getValue().size() > 1)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    private Set<UUID> attachedSetIds(UUID testSuiteId) {
        return metricSetRepository.findAttachedSets(testSuiteId).stream()
                .map(MetricSet::getId)
                .collect(Collectors.toCollection(HashSet::new));
    }

    private static Set<String> lowerNames(Collection<String> names) {
        return names.stream().map(MetricNameCollisionChecker::lower).collect(Collectors.toSet());
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static String quoted(Collection<String> names) {
        return names.stream().map(n -> "'" + n + "'").collect(Collectors.joining(", "));
    }

    private static MetricSetRuleException collision(String message) {
        return new MetricSetRuleException(MetricSetErrorCode.METRIC_NAME_COLLISION, message);
    }
}
