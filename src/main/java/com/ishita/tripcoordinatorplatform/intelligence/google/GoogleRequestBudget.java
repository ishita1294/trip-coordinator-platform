package com.ishita.tripcoordinatorplatform.intelligence.google;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// TODO: the hourly allowance is in memory per server, not shared across ECS tasks.
/** Nothing Google returns is kept after the request ends. */
@Component
public class GoogleRequestBudget {
    private static final Logger log = LoggerFactory.getLogger(GoogleRequestBudget.class);
    private static final int WINDOW_SECONDS = 3600;

    private final int requestLimit;
    private final int hourlyLimit;
    private final Clock clock;
    private final ThreadLocal<Scope> scopes = new ThreadLocal<>();
    private Instant windowStarted;
    private int hourlyCalls;

    @Value("${app.explore.parallel-evaluations:3}")
    private int parallelism = 3;

    private static final class Scope {
        final String kind;
        final Long actor;
        final long started = System.nanoTime();
        final UUID requestId = UUID.randomUUID();
        final Map<Instant, Instant> departures = new HashMap<>();
        final Map<String, Integer> operations = new TreeMap<>();
        final Map<String, Long> durations = new TreeMap<>();
        final ConcurrentMap<Object, CompletableFuture<Object>> facts = new ConcurrentHashMap<>();
        int calls;
        int reused;

        Scope(String kind, Long actor) {
            this.kind = kind;
            this.actor = actor;
        }
    }

    public record Usage(
            int requestCalls,
            int requestLimit,
            int hourlyCalls,
            int hourlyLimit,
            Instant hourlyResetsAt,
            int reusedCalls,
            Map<String, Integer> operations,
            Map<String, Long> stageMillis,
            UUID requestId) {
    }

    @Autowired
    public GoogleRequestBudget(
            @Value("${app.explore.google.max-calls-per-request:47}") int requestLimit,
            @Value("${app.explore.google.max-calls-per-hour:120}") int hourlyLimit) {
        this(requestLimit, hourlyLimit, Clock.systemUTC());
    }

    GoogleRequestBudget(int requestLimit, int hourlyLimit, Clock clock) {
        if (requestLimit < 1 || hourlyLimit < 1) {
            throw new IllegalArgumentException("Google call limits must be positive");
        }
        this.requestLimit = requestLimit;
        this.hourlyLimit = hourlyLimit;
        this.clock = clock;
        this.windowStarted = clock.instant();
    }

    public void begin(String kind) {
        begin(kind, null);
    }

    public void begin(String kind, Long actor) {
        scopes.set(new Scope(kind, actor));
    }

    /** Google rejects departure times in the past, so earlier requests are moved to two seconds from now. */
    public synchronized Instant departureAt(Instant requested) {
        var scope = scopes.get();
        if (scope == null) {
            return notBeforeSoon(requested);
        }
        return scope.departures.computeIfAbsent(requested, this::notBeforeSoon);
    }

    private Instant notBeforeSoon(Instant requested) {
        var earliest = clock.instant().plusSeconds(2);
        return requested.isBefore(earliest) ? earliest : requested;
    }

    public void end() {
        var scope = scopes.get();
        if (scope != null) {
            var usage = usage();
            log.info("EXPLORE {} completed in {} ms: {} Google attempts, {} reused; operations={}, stageMillis={}, "
                    + "hourly={}/{}, resetsAt={}, requestId={}",
                    scope.kind, (System.nanoTime() - scope.started) / 1_000_000, usage.requestCalls(),
                    usage.reusedCalls(), usage.operations(), usage.stageMillis(), usage.hourlyCalls(),
                    usage.hourlyLimit(), usage.hourlyResetsAt(), scope.requestId);
            scope.facts.clear();
        }
        scopes.remove();
    }

    private void resetWindow() {
        if (!clock.instant().isBefore(windowStarted.plusSeconds(WINDOW_SECONDS))) {
            windowStarted = clock.instant();
            hourlyCalls = 0;
        }
    }

    public synchronized int remaining() {
        resetWindow();
        var scope = scopes.get();
        int usedByRequest = scope == null ? 0 : scope.calls;
        return Math.min(requestLimit - usedByRequest, hourlyLimit - hourlyCalls);
    }

    synchronized void consume(String operation) {
        resetWindow();
        var scope = scopes.get();
        if (hourlyCalls >= hourlyLimit) {
            var resetsAt = windowStarted.plusSeconds(WINDOW_SECONDS);
            String detail = "Google application hourly call budget reached (" + hourlyLimit
                    + " attempts across all users/searches/comparisons). Results are incomplete; resets at " + resetsAt + ".";
            log.warn(detail);
            // The code and reset time let the screen tell the traveller in their own time.
            throw new ProviderUnavailableException(detail, "GOOGLE_HOURLY_LIMIT", resetsAt);
        }
        if (scope != null && scope.calls >= requestLimit) {
            throw new ProviderUnavailableException("Google per-request call budget reached (" + requestLimit
                    + " attempts). Results are incomplete; deferred candidates need a separate request.");
        }
        hourlyCalls++;
        if (scope != null) {
            scope.calls++;
            scope.operations.merge(operation, 1, Integer::sum);
        }
    }

    public synchronized Usage usage() {
        resetWindow();
        var scope = scopes.get();
        return new Usage(
                scope == null ? 0 : scope.calls,
                requestLimit,
                hourlyCalls,
                hourlyLimit,
                windowStarted.plusSeconds(WINDOW_SECONDS),
                scope == null ? 0 : scope.reused,
                scope == null ? Map.of() : Map.copyOf(scope.operations),
                scope == null ? Map.of() : Map.copyOf(scope.durations),
                scope == null ? null : scope.requestId);
    }

    public <T> T timed(String stage, Supplier<T> work) {
        long start = System.nanoTime();
        try {
            return work.get();
        } finally {
            synchronized (this) {
                var scope = scopes.get();
                if (scope != null) {
                    scope.durations.merge(stage, (System.nanoTime() - start) / 1_000_000, Long::sum);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    <T> T call(String operation, Object identity, Supplier<T> work) {
        var scope = scopes.get();
        if (scope == null) {
            begin("provider");
            try {
                return call(operation, identity, work);
            } finally {
                end();
            }
        }
        var pending = new CompletableFuture<Object>();
        var previous = scope.facts.putIfAbsent(identity, pending);
        if (previous != null) {
            synchronized (this) {
                scope.reused++;
            }
            return (T) await(previous);
        }
        try {
            consume(operation);
            T value = timed(operation, work);
            pending.complete(value);
            return value;
        } catch (RuntimeException | Error failure) {
            pending.completeExceptionally(failure);
            throw failure;
        }
    }

    public String stoppedMessage() {
        var usage = usage();
        if (usage.hourlyCalls() >= usage.hourlyLimit()) {
            return "Application-wide hourly Google allowance exhausted; resets at " + usage.hourlyResetsAt()
                    + ". Unevaluated places are not verified recommendations.";
        }
        return "Per-request Google allowance is insufficient for the next complete route assessment. "
                + "Remaining places are deferred.";
    }

    private Object await(CompletableFuture<Object> result) {
        try {
            return result.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new ProviderUnavailableException("EXPLORE provider operation failed.");
        }
    }

    public int parallelism() {
        return Math.max(1, Math.min(3, parallelism));
    }

    public <T, R> List<R> parallel(List<T> values, Function<T, R> work) {
        if (values.size() <= 1) {
            return values.stream().map(work).toList();
        }
        var scope = scopes.get();
        try (var executor = Executors.newFixedThreadPool(Math.min(parallelism(), values.size()))) {
            var tasks = values.stream().map(value -> executor.submit(() -> {
                scopes.set(scope);
                try {
                    return work.apply(value);
                } finally {
                    scopes.remove();
                }
            })).toList();
            List<R> results = new ArrayList<>();
            for (var task : tasks) {
                results.add(finished(task));
            }
            return List.copyOf(results);
        }
    }

    private <R> R finished(Future<R> task) {
        try {
            return task.get();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new ProviderUnavailableException("EXPLORE evaluation interrupted; no complete result is available.");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new ProviderUnavailableException("EXPLORE candidate evaluation failed.");
        }
    }
}
