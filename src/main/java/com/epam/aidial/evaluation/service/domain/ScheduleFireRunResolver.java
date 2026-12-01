package com.epam.aidial.evaluation.service.domain;

import static com.epam.aidial.evaluation.constants.ScheduleConstants.FIRE_DETAIL_CONCURRENCY;
import static com.epam.aidial.evaluation.constants.ScheduleConstants.FIRE_RUN_CACHE_MAX_SIZE;
import static com.epam.aidial.evaluation.constants.ScheduleConstants.FIRE_STATUS_SUCCESS;

import com.epam.aidial.evaluation.client.scheduler.DialSchedulerClient;
import com.epam.aidial.evaluation.client.scheduler.dto.SchedulerRunListItem;
import com.epam.aidial.evaluation.client.scheduler.dto.SchedulerRunResponse;
import com.epam.aidial.evaluation.configuration.properties.scheduler.SchedulerProperties;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.runner.util.AuthorizationTokenHolder;
import com.epam.aidial.evaluation.runner.util.CallerCredential;
import com.epam.aidial.evaluation.runner.util.TokenPropagationHelper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PreDestroy;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Finds the EF run each fire of a schedule started. The scheduler's fire list has no recorded response, so every
 * fire that can have started a run needs one detail call; this class keeps that affordable and harmless:
 *
 * <ul>
 *   <li>only {@code success} fires are fetched (any other fire never reached EF);
 *   <li>detail calls run with bounded concurrency, carrying the caller's credential onto the worker threads;
 *   <li>a finished fire never changes, so its extracted run id (including "no run") is cached;
 *   <li>the whole page waits at most {@code dial.scheduler.fire-detail-timeout-ms}; calls unfinished by then are
 *       cancelled so a slow scheduler cannot grow the (unbounded) executor queue with abandoned work;
 *   <li>a failed or timed-out detail call leaves that fire without a run id and is not cached, so the next request
 *       retries it. It never fails the page: the link is re-derivable.
 * </ul>
 */
@Slf4j
@Component
@LogExecution
public class ScheduleFireRunResolver {

    private final DialSchedulerClient schedulerClient;
    private final ScheduleFireRunExtractor extractor;
    private final SchedulerProperties properties;
    private final Cache<String, Optional<UUID>> finishedFireRunIds =
            Caffeine.newBuilder().maximumSize(FIRE_RUN_CACHE_MAX_SIZE).build();
    private final ExecutorService executor = Executors.newFixedThreadPool(
            FIRE_DETAIL_CONCURRENCY,
            Thread.ofVirtual().name("schedule-fire-detail-", 0).factory());

    public ScheduleFireRunResolver(
            DialSchedulerClient schedulerClient, ScheduleFireRunExtractor extractor, SchedulerProperties properties) {
        this.schedulerClient = schedulerClient;
        this.extractor = extractor;
        this.properties = properties;
    }

    /** Maps fire id to the id of the EF run it started; fires without a known run are absent. */
    public Map<String, UUID> resolveRunIds(String scheduleId, List<SchedulerRunListItem> fires) {
        final CallerCredential credential = AuthorizationTokenHolder.getCredential();
        final Map<String, CompletableFuture<Optional<UUID>>> pending = new HashMap<>();
        final Map<String, UUID> resolved = new HashMap<>();
        for (final SchedulerRunListItem fire : fires) {
            if (!FIRE_STATUS_SUCCESS.equals(fire.getStatus())) {
                continue;
            }
            final Optional<UUID> cached = finishedFireRunIds.getIfPresent(cacheKey(scheduleId, fire.getId()));
            if (cached != null) {
                cached.ifPresent(runId -> resolved.put(fire.getId(), runId));
            } else {
                pending.put(fire.getId(), fetchAsync(scheduleId, fire.getId(), credential));
            }
        }
        awaitWithinDeadline(scheduleId, pending.values());
        pending.forEach((fireId, future) -> {
            if (future.isDone() && !future.isCompletedExceptionally()) {
                future.join().ifPresent(runId -> resolved.put(fireId, runId));
            }
        });
        return resolved;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Waits for the page's detail calls for at most the configured deadline. Calls still queued or running after it
     * are cancelled: a cancelled call that has not started is skipped when a worker dequeues it, so a slow scheduler
     * cannot leave abandoned work piling up in the executor queue behind later requests. The fires concerned simply
     * come back without a run id (not cached), and the next request retries them.
     */
    private void awaitWithinDeadline(String scheduleId, Collection<CompletableFuture<Optional<UUID>>> futures) {
        if (futures.isEmpty()) {
            return;
        }
        final long timeoutMs = properties.getFireDetailTimeoutMs();
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn(
                    "Fire detail calls of schedule {} exceeded {} ms; returning the page without the unresolved run links",
                    scheduleId,
                    timeoutMs,
                    e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while reading fire details of schedule {}", scheduleId, e);
        } catch (ExecutionException e) {
            // Unreachable in practice: fetchSafely never throws. Kept so an unexpected failure still degrades.
            log.warn("Reading fire details of schedule {} failed: {}", scheduleId, e.getMessage(), e);
        } finally {
            futures.forEach(future -> future.cancel(false));
        }
    }

    private CompletableFuture<Optional<UUID>> fetchAsync(
            String scheduleId, String fireId, CallerCredential credential) {
        return CompletableFuture.supplyAsync(
                TokenPropagationHelper.withCredential(credential, () -> fetchSafely(scheduleId, fireId)), executor);
    }

    /** A failed call yields no run id and is not cached; it never fails the page since the link is re-derivable. */
    private Optional<UUID> fetchSafely(String scheduleId, String fireId) {
        try {
            return fetch(scheduleId, fireId);
        } catch (RuntimeException e) {
            log.warn(
                    "Could not read the recorded response of fire {} of schedule {}: {}",
                    fireId,
                    scheduleId,
                    e.getMessage(),
                    e);
            return Optional.empty();
        }
    }

    private Optional<UUID> fetch(String scheduleId, String fireId) {
        final SchedulerRunResponse detail = schedulerClient.getRun(scheduleId, fireId);
        final Optional<UUID> runId = extractor.extractRunId(detail.getResult());
        finishedFireRunIds.put(cacheKey(scheduleId, fireId), runId);
        return runId;
    }

    private static String cacheKey(String scheduleId, String fireId) {
        return scheduleId + ":" + fireId;
    }
}
