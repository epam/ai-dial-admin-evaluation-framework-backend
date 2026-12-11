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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Enforces "a metric name is unique, ignoring case, across the sets attached to one suite". Within one set the
 * {@code uq_tsmd_set_name} index is the real constraint; across sets only the application can check, at three
 * points: attaching sets to a suite, writing (create/rename) a metric in a set against every suite the set is
 * attached to, and copying metrics into a suite (clone, detach, merge).
 *
 * <p>Locking: every path takes the row locks of <b>all</b> affected sets in ascending id order in one statement
 * ({@link #lockAffectedSets}, {@link #lockSets}) before checking, so two writers that could introduce the same name
 * into one suite always serialize on a common set row. Must be called inside a meta transaction.
 */
@Slf4j
@Component
@LogExecution
@RequiredArgsConstructor
public class MetricNameCollisionChecker {

    private final MetricSetRepository metricSetRepository;
    private final TestSuiteMetricDefinitionRepository metricDefinitionRepository;

    /** Locks the given sets in ascending id order (single statement); unknown ids are ignored. */
    public List<MetricSet> lockSets(Collection<UUID> setIds) {
        return metricSetRepository.findAllByIdsForUpdate(setIds);
    }

    /**
     * Locks the set and every set attached to any suite the set is attached to, ascending by id. Dependents can
     * change while waiting for the locks (an attach also locks the set), so the affected ids are recomputed once
     * after locking and the lock widened if needed.
     */
    public List<MetricSet> lockAffectedSets(UUID metricSetId) {
        Set<UUID> affected = affectedSetIds(metricSetId);
        List<MetricSet> locked = metricSetRepository.findAllByIdsForUpdate(affected);
        final Set<UUID> recomputed = affectedSetIds(metricSetId);
        if (!recomputed.equals(affected)) {
            log.debug("Affected sets of {} changed while locking, widening the lock", metricSetId);
            locked = metricSetRepository.findAllByIdsForUpdate(recomputed);
        }
        return locked;
    }

    /**
     * Attach check: no two of the resulting sets may contain the same metric name (ignoring case).
     *
     * @throws MetricSetRuleException {@code METRIC_NAME_COLLISION}
     */
    public void assertNoCollisionAcross(UUID testSuiteId, Collection<UUID> resultingSetIds) {
        final Map<UUID, Set<String>> namesBySet =
                metricDefinitionRepository.findNamesGroupedByMetricSetIds(resultingSetIds);
        final Map<String, Set<UUID>> setsByName = new HashMap<>();
        namesBySet.forEach((setId, names) -> names.forEach(name ->
                setsByName.computeIfAbsent(lower(name), k -> new TreeSet<>()).add(setId)));
        final List<String> colliding = setsByName.entrySet().stream()
                .filter(e -> e.getValue().size() > 1)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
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

    private Set<UUID> affectedSetIds(UUID metricSetId) {
        final Set<UUID> affected = new HashSet<>();
        affected.add(metricSetId);
        for (MetricSetDependent suite : metricSetRepository.findDependents(metricSetId)) {
            affected.addAll(attachedSetIds(suite.getId()));
        }
        return affected;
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
