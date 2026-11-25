package com.ishita.tripcoordinatorplatform.intelligence.explore;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

// TODO: these limits are in memory per server, not shared across ECS tasks.
/** Limits concurrent searches, searches per minute and identical repeats. No provider content is kept. */
@Component
@Profile("!document-worker")
public class ExploreRequestGuard {
    private record Search(Long tripId, List<Object> inputs) {}
    private static final class Traveler {
        final Deque<Instant> starts = new ArrayDeque<>();
        final Set<Search> active = new HashSet<>();
        final Map<Search, Instant> completed = new HashMap<>();
    }
    private final Map<Long, Traveler> travelers = new HashMap<>();
    private final int concurrentLimit, travelerConcurrentLimit, requestsPerMinute, duplicateSeconds;
    private int active;

    @Autowired
    public ExploreRequestGuard(@Value("${app.explore.max-concurrent-requests:8}") int concurrentLimit,
            @Value("${app.explore.max-concurrent-per-traveler:2}") int travelerConcurrentLimit,
            @Value("${app.explore.max-requests-per-minute:6}") int requestsPerMinute,
            @Value("${app.explore.duplicate-window-seconds:5}") int duplicateSeconds) {
        if (concurrentLimit < 1 || travelerConcurrentLimit < 1 || requestsPerMinute < 1 || duplicateSeconds < 0)
            throw new IllegalArgumentException("Invalid EXPLORE request safeguards");
        this.concurrentLimit = concurrentLimit; this.travelerConcurrentLimit = travelerConcurrentLimit;
        this.requestsPerMinute = requestsPerMinute; this.duplicateSeconds = duplicateSeconds;
    }

    public Permit begin(Long tripId, Long actorId, ExploreRequest request, boolean fresh, Instant now) {
        // Observation timestamps do not make an identical fresh search new; freshness, source and accuracy changes do.
        var clarifications = ExploreRequestValidator.timeZoneClarifications(request);
        var search = new Search(tripId, Arrays.asList(request.userId(), request.originPlaceId(),
                request.location()==null?null:request.location().coordinates(), request.location()==null?null:request.location().source(),
                request.location()==null?null:request.location().accuracyMeters(), fresh, request.journeyModes(),
                request.preference() == null ? ExplorePreference.ANYTHING : request.preference(),
                request.intent(), request.workflow(), request.opportunity(), request.departureAt(), request.minimumVisitMinutes(),
                        request.scheduleTimeZone(), request.commitmentOverride(), Map.copyOf(clarifications),
                        request.evaluatedPlaceIds() == null ? Set.of() : Set.copyOf(request.evaluatedPlaceIds()), request.continuation()));
        return admit(actorId, search, now);
    }
    public Permit beginContext(Long tripId, Long actorId, Long travelerId, Long itemId, Instant now) {
        return admit(actorId, new Search(tripId, Arrays.asList("COMMITMENT_CONTEXT", travelerId, itemId)), now);
    }
    static final int ORIGIN_LOOKUPS_PER_MINUTE = 10;
    private final Map<Long, Deque<Instant>> originLookups = new HashMap<>();

    public synchronized void beginOriginLookup(Long actorId, Instant now) {
        allowLookup(originLookups, ORIGIN_LOOKUPS_PER_MINUTE, "starting-place", actorId, now);
    }

    static final int MEETING_LOOKUPS_PER_MINUTE = 10;
    private final Map<Long, Deque<Instant>> meetingLookups = new HashMap<>();

    /** The screen may ask twice in a few seconds, so repeats are allowed and never blocked as a duplicate search. */
    public synchronized void beginMeetingPointLookup(Long actorId, Instant now) {
        allowLookup(meetingLookups, MEETING_LOOKUPS_PER_MINUTE, "meeting-point", actorId, now);
    }

    private void allowLookup(Map<Long, Deque<Instant>> recent, int most, String kind, Long actorId, Instant now) {
        recent.values().forEach(starts -> starts.removeIf(at -> !at.isAfter(now.minusSeconds(60))));
        recent.values().removeIf(Deque::isEmpty);
        var starts = recent.computeIfAbsent(actorId, ignored -> new ArrayDeque<>());
        if (starts.size() >= most)
            throw limit("Too many " + kind + " lookups for this account. Retry after the rolling one-minute window.");
        starts.addLast(now);
    }

    public Permit beginComparison(Long tripId, Long userId, Object inputs, Instant now) {
        return admit(userId, new Search(tripId, List.of("SCENARIOS", inputs)), now);
    }
    private synchronized Permit admit(Long userId, Search search, Instant now) {
        travelers.values().forEach(t -> {
            t.starts.removeIf(at -> !at.isAfter(now.minusSeconds(60)));
            t.completed.values().removeIf(at -> !at.isAfter(now.minusSeconds(duplicateSeconds)));
        });
        travelers.values().removeIf(t -> t.active.isEmpty() && t.starts.isEmpty() && t.completed.isEmpty());
        if (!travelers.containsKey(userId) && travelers.size() >= 2000)
            throw limit("EXPLORE request capacity reached; retry shortly.");
        var traveler = travelers.computeIfAbsent(userId, ignored -> new Traveler());
        if (traveler.active.contains(search))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This same EXPLORE search is already running. Wait for its result.");
        if (traveler.completed.containsKey(search))
            throw limit("This same search just completed. Wait " + duplicateSeconds + " seconds to refresh, or change your search inputs.");
        if (traveler.starts.size() >= requestsPerMinute)
            throw limit("Too many EXPLORE searches for this account. Retry after the rolling one-minute window.");
        if (traveler.active.size() >= travelerConcurrentLimit)
            throw limit("This account already has " + travelerConcurrentLimit + " searches finishing. Retry shortly.");
        if (active >= concurrentLimit) throw limit("EXPLORE capacity is temporarily full. Retry shortly.");
        traveler.starts.addLast(now); traveler.active.add(search); active++;
        return new Permit(traveler, search);
    }
    private ResponseStatusException limit(String message) { return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message); }

    public final class Permit implements AutoCloseable {
        private final Traveler traveler;
        private final Search search;
        private boolean successful, closed;
        private Permit(Traveler traveler, Search search) { this.traveler = traveler; this.search = search; }
        public void succeeded() { successful = true; }
        @Override public void close() {
            synchronized (ExploreRequestGuard.this) {
                if (closed) return;
                closed = true; traveler.active.remove(search); active--;
                if (successful) traveler.completed.put(search, Instant.now());
            }
        }
    }
}
