package com.ishita.tripcoordinatorplatform.intelligence.explore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import static com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility.*;

/**
 * The Explore feature: finds places a traveler can visit in a free-time window and checks each can be reached in time for the next
 * booking. It reads the participant's schedule, uses Google Places and routes within the paid-call budget, and saves nothing. Not loaded
 * in the document worker.
 */
@Profile("!document-worker")
@Service
public class ExploreService {
    private static final Logger LOG = LoggerFactory.getLogger(ExploreService.class);
    private final CommitmentResolver commitments;
    private final com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities opportunities;
    private final PlacesProvider places;
    private final FeasibilityEngine feasibility;
    private final GroundedExploreRanker ranker;
    private final int radius, locationMaxAge;
    @Value("${app.explore.initial-evaluation-count:8}")
    private int initialEvaluationCount = 8;
    @Value("${app.explore.desired-feasible-count:4}")
    private int desiredFeasibleCount = 4;
    private final ExploreRequestGuard requestGuard;
    private final com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget googleBudget;

    public ExploreService(CommitmentResolver commitments, PlacesProvider places, FeasibilityEngine feasibility,
            GroundedExploreRanker ranker, @Value("${app.explore.radius-meters:2000}") int radius,
            @Value("${app.explore.location-max-age-seconds:300}") int locationMaxAge,
            ExploreRequestGuard requestGuard,
            com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget googleBudget,
            com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities opportunities) {
        this.opportunities = opportunities;
        this.requestGuard = requestGuard;
        this.googleBudget = googleBudget;
        this.commitments = commitments;
        this.places = places;
        this.feasibility = feasibility;
        this.ranker = ranker;
        if (radius < 100 || radius > 5000 || locationMaxAge < 1) {
            throw new IllegalArgumentException("Invalid EXPLORE cost/freshness safeguards");
        }
        this.radius = radius;
        this.locationMaxAge = locationMaxAge;
    }

    /** Where a trip's own notes are read from; left empty in unit tests that do not need it. */
    @Autowired(required = false)
    private TripRepository tripRepository;

    /** The traveller's own notes for the trip, passed to the ranking as wishes; null when there are none. */
    private String travellerNotes(Long tripId) {
        if (tripRepository == null) return null;
        return tripRepository.findById(tripId).map(t -> t.getTripNotes()).orElse(null);
    }

    /** Ranks the places; the trip's notes are passed only when it has some, so a trip without notes is ranked exactly as before. */
    private GroundedExploreRanker.Ranking rankWithNotes(List<VisitFeasibility> places, ExploreRequest request, Long tripId) {
        String notes = travellerNotes(tripId);
        return notes == null ? ranker.rank(places, preference(request)) : ranker.rank(places, preference(request), notes);
    }

    /** Same as rankWithNotes, for open-ended discovery. */
    private GroundedExploreRanker.OpenRanking rankOpenWithNotes(List<OpenEndedAssessment> places,
            ExploreRequest request, Long tripId) {
        String notes = travellerNotes(tripId);
        return notes == null ? ranker.rankOpenEnded(places, preference(request))
                : ranker.rankOpenEnded(places, preference(request), notes);
    }

    public CommitmentResolver.Resolution context(Long tripId, Long userId) { return context(tripId, userId, null); }

    public record Bootstrap(com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Schedule schedule,
            CommitmentResolver.Resolution context, int startTimeSchemaVersion, List<Commitment> calendarCommitments) {
        public Bootstrap(com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Schedule schedule,
                CommitmentResolver.Resolution context) {
            this(schedule, context, 2, List.of());
        }

        public Bootstrap(com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Schedule schedule,
                CommitmentResolver.Resolution context, int version) {
            this(schedule, context, version, List.of());
        }
    }

    /**
     * Starts the Explore screen for a traveler: the free-time windows from their schedule, using the given time-zone answers and
     * completion times.
     */
    public Bootstrap bootstrap(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt) {
        return bootstrap(tripId, userId, clarifications, completedAt, Map.of());
    }

    /**
     * Same as above, also taking the expected end times the traveler gave for earlier activities. Reads the database only and uses no paid
     * search.
     */
    public Bootstrap bootstrap(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt,
            Map<Long, Instant> expectedEnds) {
        if (userId == null || userId <= 0)
            throw new IllegalArgumentException("Traveler is required");
        Instant now = Instant.now();
        // Like the existing opportunity API, this authorized DB-only preview consumes no paid-search admission slot.
        googleBudget.begin("bootstrap");
        try {
            var snapshot = googleBudget.timed("scheduleRead",
                    () -> expectedEnds.isEmpty() ? opportunities.snapshot(tripId, userId, clarifications, completedAt, now)
                            : opportunities.snapshot(tripId, userId, clarifications, completedAt, expectedEnds, now));
            var inputs = new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext(userId, null, null,
                    clarifications);
            var context = googleBudget.timed("commitmentResolution",
                    () -> commitments.previewScheduled(snapshot.commitments(), inputs, now, now.plusSeconds(20)));
            // Calendar visibility must not depend on whether the personal hours produce a window.
            // Reuse the authorized snapshot and the same deterministic arrival/timezone policy;
            // previewScheduled explicitly forbids provider lookup.
            var calendarCommitments = snapshot.commitments().stream().filter(item -> item.hard())
                    .map(item -> context.next() != null && Objects.equals(context.next().itineraryItemId(), item.id())
                            ? context.next()
                            : commitments.previewScheduled(List.of(item), inputs, now, now.plusSeconds(20)).next())
                    .filter(Objects::nonNull).toList();
            return new Bootstrap(snapshot.schedule(), context, 2, calendarCommitments);
        } finally {
            googleBudget.end();
        }
    }

    public CommitmentResolver.Resolution context(Long tripId, Long userId, Long itemId) { return context(tripId, userId, itemId, userId); }

    /** Works out the commitment (the next booking the traveler must reach) for one itinerary item. */
    public CommitmentResolver.Resolution context(Long tripId, Long userId, Long itemId, Long actorId) {
        return context(tripId, userId, itemId, actorId, null, Map.of());
    }

    /** Same as above, but with the traveler's own choice of commitment and time-zone answers; too many answers are refused. */
    public CommitmentResolver.Resolution context(Long tripId, Long userId, Long itemId, Long actorId,
            com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection selection,
            Map<Long, String> clarifications) {
        if (userId == null || userId <= 0)
            throw new IllegalArgumentException("Traveler is required");
        if (clarifications.size() > 100
                || clarifications.values().stream().anyMatch(z -> z == null || !java.time.ZoneId.getAvailableZoneIds().contains(z)))
            throw new IllegalArgumentException("Choose a valid IANA timezone.");
        if (selection != null && selection.timeZone() != null && !selection.timeZone().isBlank()
                && !java.time.ZoneId.getAvailableZoneIds().contains(selection.timeZone()))
            throw new IllegalArgumentException("Choose a valid IANA timezone.");
        if (selection != null && (selection.itineraryItemId() == null || !selection.itineraryItemId().equals(itemId)
                || (selection.arrivalLeadMinutes() != null
                        && (selection.arrivalLeadMinutes() < 0 || selection.arrivalLeadMinutes() > 1440))))
            throw new IllegalArgumentException("Invalid commitment confirmation.");
        Instant now = Instant.now();
        try (var permit = requestGuard.beginContext(tripId, actorId, userId, itemId, now)) {
            googleBudget.begin("context", actorId);
            try {
                var inputs = new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext(userId, null,
                        selection == null && itemId != null
                                ? new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection(itemId, null,
                                        null, null, null)
                                : selection,
                        clarifications);
                var context = (itemId == null ? commitments.resolve(tripId, inputs, now, now.plusSeconds(20))
                        : commitments.resolveItem(tripId, inputs, itemId, now, now.plusSeconds(20)));
                if (!context.status().equals("DESTINATION_LOOKUP_UNAVAILABLE"))
                    permit.succeeded();
                return context;
            } finally {
                googleBudget.end();
            }
        }
    }

    /** Searches for the meeting point of a commitment by name (2 to 160 characters), as one guarded and budgeted Google lookup. */
    public CommitmentResolver.Resolution meetingPoints(Long tripId, Long travelerId, Long itemId, String query, Long actorId) {
        if (travelerId == null || travelerId <= 0 || itemId == null || query == null || query.trim().length() < 2 || query.length() > 160)
            throw new IllegalArgumentException("Enter a meeting-point name (2–160 characters).");
        try (var permit = requestGuard.beginContext(tripId, actorId, travelerId, itemId, Instant.now())) {
            googleBudget.begin("context", actorId);
            try {
                var result = commitments.meetingPoints(tripId, travelerId, itemId, query, Instant.now());
                permit.succeeded();
                return result;
            } finally {
                googleBudget.end();
            }
        }
    }

    public java.util.List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination> origins(Long tripId, Long travelerId,
            String query, Long actorId) {
        return origins(tripId, travelerId, query, actorId, null);
    }

    public java.util.List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination> origins(Long tripId, Long travelerId,
            String query, Long actorId,
            com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates bias) {
        return origins(tripId, travelerId, query, actorId, bias, null, null);
    }

    public java.util.List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination> origins(Long tripId, Long travelerId,
            String query, Long actorId,
            com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates bias, Long originItemId, Long nextItemId) {
        if (query == null || query.trim().length() < 2 || query.length() > 160)
            throw new IllegalArgumentException("Enter a place name or address (2–160 characters).");
        String text = query.trim();
        // A text search requests candidates, not a verified departure location.
        // Optional coordinates guide the provider; selection and routing checks remain separate.
        try (var permit = requestGuard.beginContext(tripId, actorId, travelerId, null, Instant.now())) {
            googleBudget.begin("origin", actorId);
            try {
                var result = places.findDestinations(new PlacesProvider.DestinationQuery(text, null, null, bias));
                permit.succeeded();
                return result;
            } finally {
                googleBudget.end();
            }
        }
    }

    /** Loads the traveler's schedule, using the expected end times from the selected window when there are any. */
    private com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Snapshot scheduleSnapshot(Long tripId,
            ExploreRequest request, Map<Long, String> clarifications, Instant now) {
        var selected = request.opportunity();
        return selected == null || selected.expectedEnds().isEmpty()
                ? opportunities.snapshot(tripId, request.userId(), clarifications, selected == null ? Map.of() : selected.completedAt(),
                        now)
                : opportunities.snapshot(tripId, request.userId(), clarifications, selected.completedAt(), selected.expectedEnds(), now);
    }

    /** Reads the schedule again, in the same way, to check the selected window is still valid. */
    private com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Schedule revalidateSchedule(Long tripId,
            ExploreRequest request, Map<Long, String> clarifications, Instant now) {
        var selected = request.opportunity();
        return selected == null || selected.expectedEnds().isEmpty()
                ? opportunities.read(tripId, request.userId(), clarifications, selected == null ? Map.of() : selected.completedAt(), now)
                : opportunities.read(tripId, request.userId(), clarifications, selected.completedAt(), selected.expectedEnds(), now);
    }

    public record WindowPreview(String revision, Long directTravelSeconds, Long discretionaryMinutes, String status,
            java.util.List<String> warnings, Instant assessedAt, Instant expiresAt, ExplorationStartPlanner.Plan explorationStart,
            ExploreRequest.JourneyModes journeyModes) {
        public WindowPreview(String revision, Long seconds, Long minutes, String status, List<String> warnings, Instant assessed,
                Instant expires, ExplorationStartPlanner.Plan start) {
            this(revision, seconds, minutes, status, warnings, assessed, expires, start, null);
        }

        /** Returns a copy of the preview with the given journey modes. */
        public WindowPreview withModes(ExploreRequest.JourneyModes modes) {
            return new WindowPreview(revision, directTravelSeconds, discretionaryMinutes, status, warnings, assessedAt, expiresAt,
                    explorationStart, modes);
        }

        public WindowPreview(String revision, Long directTravelSeconds, Long discretionaryMinutes, String status, List<String> warnings,
                Instant assessedAt, Instant expiresAt) {
            this(revision, directTravelSeconds, discretionaryMinutes, status, warnings, assessedAt, expiresAt, null);
        }

        public WindowPreview(String revision, Long directTravelSeconds, Long discretionaryMinutes, String status, List<String> warnings) {
            this(revision, directTravelSeconds, discretionaryMinutes, status, warnings, Instant.now(), Instant.now().plusSeconds(300),
                    null);
        }

        /** Returns a copy of the preview with the given exploration start plan. */
        public WindowPreview withStart(ExplorationStartPlanner.Plan plan) {
            return new WindowPreview(revision, directTravelSeconds, discretionaryMinutes, status, warnings, assessedAt, expiresAt, plan,
                    journeyModes);
        }
    }

    /** Gives a quick preview of the selected free-time window (travel time and time left over) without searching for places. */
    public WindowPreview windowPreview(Long tripId, ExploreRequest input, Long actorId) {
        validate(input);
        if (input.opportunity() == null)
            throw new IllegalArgumentException("Select a detected selectedWindow.");
        Instant now = Instant.now();
        var clarifications = new HashMap<Long, String>();
        if (input.timeZoneClarifications() != null)
            input.timeZoneClarifications().forEach(c -> clarifications.put(c.itineraryItemId(), c.timeZone()));
        var snapshot = scheduleSnapshot(tripId, input, clarifications, now);
        var selectedWindow = opportunities.require(snapshot.schedule(), input.opportunity());
        validateContinuationContext(input, snapshot.schedule().revision());
        Instant requested = selectedWindow.earliestStart().isAfter(now) ? selectedWindow.earliestStart() : now;
        if (input.departureAt() != null && input.departureAt().isAfter(requested))
            requested = input.departureAt();
        final Instant requestedStart = requested;
        if (!requested.isBefore(selectedWindow.latestEnd()))
            throw new IllegalArgumentException("This window has ended.");
        var later = input.startContext() == null ? null : input.startContext().requestedAt();
        var earliest = selectedWindow.earliestStart().isAfter(now) ? selectedWindow.earliestStart() : now;
        if (later != null && (later.isBefore(earliest) || !later.isBefore(selectedWindow.latestEnd())))
            throw new IllegalArgumentException("The requested start must be current/future and within the selected opportunity.");
        ExplorationStartPlanner.validateContext(input, selectedWindow);
        var override = input.commitmentOverride();
        if (override != null && (selectedWindow.constrainingCommitment() == null
                || !selectedWindow.constrainingCommitment().itineraryItemId().equals(override.itineraryItemId())))
            throw new IllegalArgumentException("Meeting point must belong to this window.");
        try (var permit = requestGuard.beginComparison(tripId, actorId, List.of("WINDOW_PREVIEW", input), now)) {
            googleBudget.begin(input.originPlaceId() == null ? "window-preview" : "window-preview-origin", actorId);
            try {
                final var request = OriginLocationResolver.resolve(input, places, googleBudget);
                final var window = EndingLocationResolver.resolve(selectedWindow, request, now, places, googleBudget);
                CommitmentResolver.Resolution resolution = null;
                if (window.constrainingCommitment() != null) {
                    var selection = override == null
                            ? new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection(
                                    window.constrainingCommitment().itineraryItemId(), null, null, null, null)
                            : new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection(
                                    override.itineraryItemId(), override.destination(), override.timeZone(), override.arrivalLeadMinutes(),
                                    override.placeId());
                    resolution = commitments
                            .resolveScheduled(
                                    snapshot.commitments().stream()
                                            .filter(item -> item.id()
                                                    .equals(window.constrainingCommitment().itineraryItemId()))
                                            .toList(),
                                    new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext(
                                            request.userId(), null, selection, clarifications),
                                    requestedStart, now.plusSeconds(20));
                    if (!resolution.status().equals("READY"))
                        return new WindowPreview(snapshot.schedule().revision(), null, null, "PROVISIONAL", resolution.warnings())
                                .withModes(request.journeyModes());
                }
                final Instant arrivalDeadline = resolution == null ? window.latestEnd()
                        : resolution.next().requiredArrivalAt().isBefore(window.latestEnd()) ? resolution.next().requiredArrivalAt()
                                : window.latestEnd();
                var start = googleBudget.timed("repositioning",
                        () -> ExplorationStartPlanner.calculate(request, window, request.mode(), requestedStart, now, arrivalDeadline,
                                (from, to, mode, time, arrival) -> feasibility.directRoute(from, to, mode, time)));
                if (!start.status().equals("READY"))
                    return new WindowPreview(snapshot.schedule().revision(), null, null,
                            start.status().equals("INFEASIBLE") ? "NO_DISCRETIONARY_TIME" : "PROVISIONAL", start.warnings())
                            .withStart(start).withModes(request.journeyModes());
                Long seconds = 0L;
                if (resolution != null) {
                    final var next = resolution.next();
                    var route = feasibility.directRoute(request.location().coordinates(), next.destination(),
                            request.effectiveOnwardMode(request.mode()), start.explorationAt());
                    if (route.isEmpty())
                        return new WindowPreview(snapshot.schedule().revision(), null, null, "PROVISIONAL",
                                List.of("Direct travel is unavailable for this mode.")).withStart(start).withModes(request.journeyModes());
                    if (!route.get().warnings().isEmpty())
                        return new WindowPreview(snapshot.schedule().revision(), null, null, "PROVISIONAL", route.get().warnings())
                                .withStart(start).withModes(request.journeyModes());
                    seconds = Duration.between(start.explorationAt(), route.get().arrivalAt()).toSeconds();
                }
                if (!revalidateSchedule(tripId, request, clarifications, Instant.now()).revision().equals(snapshot.schedule().revision()))
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                            "Schedule changed during the preview.");
                long discretionary = Duration.between(start.explorationAt(),
                        resolution == null ? window.latestEnd()
                                : window.latestEnd().isBefore(resolution.next().requiredArrivalAt().minusSeconds(seconds))
                                        ? window.latestEnd()
                                        : resolution.next().requiredArrivalAt().minusSeconds(seconds))
                        .toMinutes();
                permit.succeeded();
                return new WindowPreview(snapshot.schedule().revision(), seconds, Math.max(0, discretionary),
                        discretionary <= 0 ? "NO_DISCRETIONARY_TIME" : "ESTIMATE", window.reasons()).withStart(start)
                        .withModes(request.journeyModes());
            } finally {
                googleBudget.end();
            }
        }
    }

    public ExploreResponse explore(Long tripId, ExploreRequest request) { return explore(tripId, request, request.userId()); }

    /**
     * Runs an Explore search. Refuses a location time in the future, decides whether the location is recent and accurate enough to count
     * as fresh, and then searches.
     */
    public ExploreResponse explore(Long tripId, ExploreRequest request, Long actorId) {
        validate(request);
        Instant now = Instant.now();
        if (request.location() != null && request.location().observedAt().isAfter(now.plusSeconds(60))) {
            throw new IllegalArgumentException("Location observation timestamp is in the future");
        }
        boolean fresh = request.location() != null && !request.location().observedAt().isBefore(now.minusSeconds(locationMaxAge))
                && (request.location().accuracyMeters() == null || request.location().accuracyMeters() <= 500)
                && (request.location()
                        .source() != com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation.Source.DEVICE
                        || request.location().accuracyMeters() != null);
        try (var permit = requestGuard.begin(tripId, actorId, request, fresh, now)) {
            googleBudget.begin(request.originPlaceId() == null ? "discovery" : "discovery-origin", actorId);
            try {
                var response = search(tripId, request, fresh, now);
                boolean providerUnavailable = response.contextStatus().equals("DESTINATION_LOOKUP_UNAVAILABLE")
                        || response.openEnded().stream()
                                .anyMatch(candidate -> candidate.reasons().stream()
                                        .anyMatch(reason -> reason.code().equals("ROUTING_PROVIDER_UNAVAILABLE")))
                        || response.conditional().stream().anyMatch(candidate -> candidate.reasons().stream()
                                .anyMatch(reason -> reason.code().equals("ROUTING_PROVIDER_UNAVAILABLE")));
                if (!providerUnavailable)
                    permit.succeeded();
                return response;
            } finally {
                googleBudget.end();
            }
        }
    }

    /**
     * Does the search: works out the commitment to reach, finds nearby places, checks which can be reached in time, and sorts them into
     * feasible, conditional and excluded.
     */
    private ExploreResponse search(Long tripId, ExploreRequest input, boolean fresh, Instant now) {
        Instant deadline = now.plusSeconds(45);
        var override = input.commitmentOverride();
        var selection = override == null ? null
                : new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection(
                        override.itineraryItemId(), override.destination(), override.timeZone(), override.arrivalLeadMinutes(),
                        override.placeId());
        var commitmentContext = new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext(input.userId(),
                input.scheduleTimeZone(), selection,
                input.timeZoneClarifications() == null ? Map.of()
                        : input.timeZoneClarifications().stream().collect(
                                java.util.stream.Collectors.toMap(ExploreRequest.TimeZoneClarification::itineraryItemId,
                                        ExploreRequest.TimeZoneClarification::timeZone)));
        var snapshot = googleBudget.timed("scheduleRead",
                () -> scheduleSnapshot(tripId, input, commitmentContext.timeZoneClarifications(), now));
        var schedule = snapshot.schedule();
        var selectedWindow = input.opportunity() == null ? null : opportunities.require(snapshot.schedule(), input.opportunity());
        ExplorationStartPlanner.validateContext(input, selectedWindow);
        final var selectedContext = selectedWindow != null && selectedWindow.constrainingCommitment() != null && selection == null
                ? new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext(input.userId(), null,
                        new com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection(
                                selectedWindow.constrainingCommitment().itineraryItemId(), null, null, null, null),
                        commitmentContext.timeZoneClarifications())
                : commitmentContext;
        if (selectedWindow != null && override != null && (selectedWindow.constrainingCommitment() == null
                || !selectedWindow.constrainingCommitment().itineraryItemId().equals(override.itineraryItemId())))
            throw new IllegalArgumentException("Arrival settings must belong to the selected opportunity commitment.");
        Instant requestedDeparture = input.departureAt() == null
                ? (selectedWindow == null || selectedWindow.earliestStart().isBefore(now) ? now : selectedWindow.earliestStart())
                : input.departureAt();
        if (requestedDeparture.isBefore(now.minusSeconds(5))
                || (selectedWindow != null && (requestedDeparture.isBefore(selectedWindow.earliestStart())
                        || !requestedDeparture.isBefore(selectedWindow.latestEnd()))))
            throw new IllegalArgumentException("Departure must be current/future and within the selected opportunity.");
        var requestedStart = input.startContext() == null ? null : input.startContext().requestedAt();
        var earliestStart = selectedWindow == null || selectedWindow.earliestStart().isBefore(now) ? now : selectedWindow.earliestStart();
        if (requestedStart != null && (requestedStart.isBefore(earliestStart)
                || selectedWindow != null && !requestedStart.isBefore(selectedWindow.latestEnd())))
            throw new IllegalArgumentException("The requested start must be current/future and within the selected opportunity.");
        if (input.workflow() != ExploreRequest.Workflow.OPEN_ENDED) {
            // An intended free-from time is not evidence that a known appointment has ended.
            for (var item : snapshot.commitments()) {
                if (!item.hard() || item.end() == null || item.timeZone() == null || item.endTimeZone() == null)
                    continue;
                var startOffsets = ZoneId.of(item.timeZone()).getRules().getValidOffsets(item.start());
                var endOffsets = ZoneId.of(item.endTimeZone()).getRules().getValidOffsets(item.end());
                if (startOffsets.size() != 1 || endOffsets.size() != 1)
                    continue;
                if (!requestedDeparture.isBefore(item.start().toInstant(startOffsets.getFirst()))
                        && requestedDeparture.isBefore(item.end().toInstant(endOffsets.getFirst())))
                    throw new IllegalArgumentException("Your free-from time overlaps a confirmed commitment. Choose a time after it ends.");
            }
        }
        var continuation = input.continuation();
        validateContinuationContext(input, schedule.revision());
        if (continuation != null && (continuation.radiusMeters() < 300 || continuation.radiusMeters() > switch (input.mode()) {
        case WALK -> radius * 2;
        case DRIVE -> radius * 5;
        case TRANSIT -> radius * 3;
        }))
            throw new IllegalArgumentException("Discovery coverage no longer matches these search inputs. Start a fresh search.");
        final var request = OriginLocationResolver.resolve(input, places, googleBudget);
        if (input.originPlaceId() != null)
            fresh = true; // Fresh provider observation, never the saved identity alone.
        var resolution = googleBudget
                .timed("commitmentResolution",
                        () -> (request.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                                || selectedWindow != null && selectedWindow.constrainingCommitment() == null
                                        ? new CommitmentResolver.Resolution(null,
                                                selectedWindow != null ? "WINDOW_WITHOUT_NEXT_COMMITMENT" : "OPEN_ENDED",
                                                List.of(), List.of())
                                        : commitments
                                                .resolveScheduled(
                                                        selectedWindow == null ? snapshot.commitments()
                                                                : snapshot.commitments().stream().filter(item -> item.id()
                                                                        .equals(selectedWindow.constrainingCommitment()
                                                                                .itineraryItemId()))
                                                                        .toList(),
                                                        selectedContext, requestedDeparture, deadline)));
        if (selectedWindow != null && selectedWindow.constrainingCommitment() != null && resolution.next() != null
                && resolution.next().startsAt() != null
                && !resolution.next().startsAt().equals(selectedWindow.constrainingCommitment().start()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "Verified destination timezone changes this opportunity. Recalculate with its verified item-specific timezone.");
        boolean openEnded = request.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                || (request.workflow() != ExploreRequest.Workflow.COMMITMENT_AWARE && selectedWindow == null
                        && resolution.status().equals("NO_FUTURE_COMMITMENT"));
        if (openEnded)
            resolution = new CommitmentResolver.Resolution(null, "OPEN_ENDED", List.of(), List.of());
        List<String> warnings = new ArrayList<>(resolution.warnings());
        if (selectedWindow != null)
            warnings.addAll(selectedWindow.reasons());
        if (selectedWindow != null && selectedWindow.constrainingCommitment() == null)
            warnings.add("This window ends at the trip-day boundary; no onward destination or commitment arrival is assumed.");
        if (requestedDeparture.isAfter(now.plusSeconds(300)) && request.location()
                .source() == com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation.Source.DEVICE) {
            fresh = false;
            warnings.add("Device location cannot establish your future departure position. Confirm a planned starting point.");
        }
        warnings.add(openEnded
                ? "Open-ended discovery checks outbound travel and published hours, not schedule fit. No onward route, arrival deadline or "
                        + "visiting window is assumed."
                : "Feasible means a calculated schedule fit, not guaranteed entry, seating or admission availability.");
        warnings.add("Routing/opening facts are Google Maps estimates; refresh before acting. No location history is saved.");
        if (!fresh)
            warnings.add("Your location is stale or imprecise; results require a fresh location.");
        if (!openEnded && !resolution.status().equals("WINDOW_WITHOUT_NEXT_COMMITMENT")
                && (resolution.next() == null || !resolution.status().equals("READY"))) {
            return response(now, request, fresh, resolution, "NOT_RUN", warnings, List.of(), List.of(), 0);
        }
        final var window = EndingLocationResolver.resolve(selectedWindow, request, now, places, googleBudget);
        final Instant arrivalLimit = openEnded ? null
                : window == null ? resolution.next().requiredArrivalAt()
                        : resolution.next() == null ? window.latestEnd()
                                : resolution.next().requiredArrivalAt().isBefore(window.latestEnd()) ? resolution.next().requiredArrivalAt()
                                        : window.latestEnd();
        var startPlan = googleBudget.timed("repositioning",
                () -> ExplorationStartPlanner.calculate(request, window, request.mode(), requestedDeparture, now, arrivalLimit,
                        (from, to, mode, time, arrival) -> feasibility.directRoute(from, to, mode, time)));
        ExplorationStartPlanner.requireReady(startPlan);
        final Instant departure = startPlan.explorationAt();
        if (departure.isAfter(now.plusSeconds(300)) && request.location()
                .source() == com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation.Source.DEVICE)
            fresh = false;
        if (!openEnded && resolution.next() != null && !resolution.next().requiredArrivalAt().isAfter(departure)) {
            warnings.add("The required arrival deadline has already passed; go to the commitment rather than exploring.");
            return new ExploreResponse(now, expiration(now, request, fresh), request.location(), fresh, resolution.next(),
                    "ARRIVAL_DEADLINE_PASSED", "NOT_RUN", warnings, List.of(), List.of(), 0, resolution.destinationChoices())
                    .withModes(request.journeyModes());
        }
        // Same local discovery pool for equivalent inputs in every mode. Mode affects routes, not local admission.
        long spare = openEnded ? 0
                : Math.max(0, Duration
                        .between(departure,
                                window != null && window.constrainingCommitment() == null ? window.latestEnd()
                                        : resolution.next().requiredArrivalAt())
                        .toMinutes()
                        - (request.minimumVisitMinutes() == null ? 0 : request.minimumVisitMinutes()));
        int searchRadius = openEnded ? radius * 2 : (int) Math.max(300, Math.min(radius * 2, spare * 60 / 3));
        int widerRadius = switch (request.mode()) {
        case WALK -> searchRadius;
        case DRIVE -> openEnded ? radius * 5 : (int) Math.max(searchRadius, Math.min(radius * 5, spare * 350 / 3));
        case TRANSIT -> openEnded ? radius * 3 : (int) Math.max(searchRadius, Math.min(radius * 3, spare * 180 / 3));
        };
        Set<String> evaluated = new LinkedHashSet<>(request.evaluatedPlaceIds() == null ? List.of() : request.evaluatedPlaceIds());
        List<VisitFeasibility> assessed = new ArrayList<>();
        List<OpenEndedAssessment> openAssessments = new ArrayList<>();
        List<ExploreResponse.CandidateDecision> decisions = new ArrayList<>();
        Set<String> discovered = new LinkedHashSet<>();
        Map<String, com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate> facts = new HashMap<>();
        boolean widened = continuation != null && continuation.widened();
        int coverageRadius = continuation == null ? searchRadius : continuation.radiusMeters();
        List<String> poolIds;
        if (continuation != null && !continuation.pendingPlaceIds().isEmpty()) {
            // Refresh the selected coverage once: one Nearby call is cheaper than one Details call per pending ID.
            // Only IDs/coverage survive between requests; Google content is never cached across requests.
            final int refreshRadius = coverageRadius;
            var found = googleBudget.timed("continuationDiscovery", () -> discover(request, refreshRadius, departure, warnings));
            found.forEach(p -> facts.put(p.id(), p));
            var ids = new LinkedHashSet<>(continuation.pendingPlaceIds());
            found.forEach(p -> ids.add(p.id()));
            poolIds = List.copyOf(ids);
        } else if (continuation != null && (widened || widerRadius <= searchRadius)) {
            poolIds = List.of();
        } else {
            if (continuation != null) {
                widened = true;
                coverageRadius = widerRadius;
            }
            final int discoverRadius = coverageRadius;
            var found = googleBudget.timed("discovery", () -> discover(request, discoverRadius, departure, warnings));
            found.forEach(p -> facts.put(p.id(), p));
            poolIds = found.stream().map(com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate::id).toList();
        }
        int excluded = 0, checked = 0;
        boolean stopped = false;
        String stopReason = null;
        final boolean locationFresh = fresh;
        final boolean isOpen = openEnded;
        final var nextCommitment = resolution.next();
        for (int pool = 0; pool < 2; pool++) {
            var eligible = new ArrayList<String>();
            for (String id : poolIds) {
                if (!discovered.add(id))
                    continue;
                var place = facts.get(id);
                if (evaluated.contains(id)) {
                    decisions.add(decision(id, place, request, "PREVIOUSLY_EVALUATED", List.of()));
                } else if (place != null && !CandidateSelection.relevant(place, preference(request), request.intent())) {
                    decisions.add(decision(id, place, request, "IRRELEVANT",
                            List.of(CandidateSelection.rejection(place, preference(request), request.intent()))));
                } else
                    eligible.add(id);
            }
            int index = 0;
            while (index < eligible.size()) {
                int worstCase = (isOpen ? 1 : routeCallsPerCandidate(request.effectiveOnwardMode(request.mode())))
                        + (eligible.subList(index, eligible.size()).stream().anyMatch(id -> !facts.containsKey(id)) ? 1 : 0);
                // Queue the initial cohort together; three workers remain the concurrency ceiling.
                // Avoid a new barrier after every three candidates.
                int count = Math.min(eligible.size() - index, googleBudget.remaining() / worstCase);
                if (checked < initialEvaluationCount)
                    count = Math.min(count, initialEvaluationCount - checked);
                else {
                    long good = isOpen
                            ? openAssessments.stream().filter(c -> c.suitability() == OpenEndedAssessment.Suitability.SUITABLE).count()
                            : assessed.stream().filter(c -> c.status() == Status.FEASIBLE).count();
                    count = Math.min(count, Math.max(1, desiredFeasibleCount - (int) good));
                }
                if (stopped || count == 0 || !Instant.now().isBefore(deadline)) {
                    if (!stopped)
                        stopReason = !Instant.now().isBefore(deadline) ? "REQUEST_TIME_BUDGET" : "GOOGLE_CALL_BUDGET";
                    stopped = true;
                    break;
                }
                var batch = List.copyOf(eligible.subList(index, Math.min(eligible.size(), index + count)));
                var results = googleBudget.timed("candidateEvaluation",
                        () -> (googleBudget.parallel(batch, id -> {
                            var place = facts.get(id);
                            try {
                                if (place == null)
                                    place = places.candidate(id);
                                if (place == null || !CandidateSelection.relevant(place, preference(request), request.intent()))
                                    return new Evaluation(id, place, null, null, place == null ? "ACTIVITY_RELEVANCE_UNVERIFIED"
                                            : CandidateSelection.rejection(place, preference(request), request.intent()));
                                if (continuation != null && request.location().coordinates()
                                        .distanceMetersTo(place.coordinates()) > continuation.radiusMeters())
                                    return new Evaluation(id, place, null, null, "OUTSIDE_DISCOVERY_COVERAGE");
                                return isOpen
                                        ? new Evaluation(id, place, null,
                                                feasibility.assessOpenEnded(place, request.location(), locationFresh, request.mode(),
                                                        request.minimumVisitMinutes(), departure, deadline),
                                                null)
                                        : new Evaluation(id, place,
                                                nextCommitment == null
                                                        ? feasibility.assessWithoutNextCommitment(place, request.location(), locationFresh,
                                                                request.mode(), request.minimumVisitMinutes(), departure,
                                                                window.latestEnd(), deadline)
                                                        : feasibility.assess(place, request.location(), locationFresh, request.mode(),
                                                                request.effectiveOnwardMode(request.mode()), nextCommitment,
                                                                request.minimumVisitMinutes(), departure, deadline,
                                                                window == null ? null : window.latestEnd()),
                                                null, null);
                            } catch (ProviderUnavailableException failure) {
                                return new Evaluation(id, place, null, null, "PLACE_FACTS_UNAVAILABLE");
                            }
                        })));
                for (var result : results) {
                    var place = result.place();
                    if (result.problem() != null) {
                        decisions.add(decision(result.id(), place, request,
                                result.problem().equals("PLACE_FACTS_UNAVAILABLE") ? "UNASSESSED" : "IRRELEVANT",
                                List.of(result.problem())));
                        continue;
                    }
                    evaluated.add(result.id());
                    checked++;
                    if (isOpen) {
                        var assessment = result.open();
                        decisions.add(decision(result.id(), place, request, assessment.suitability().name(),
                                assessment.reasons().stream().map(Reason::code).toList()));
                        if (assessment.suitability() == OpenEndedAssessment.Suitability.UNAVAILABLE)
                            excluded++;
                        else
                            openAssessments.add(assessment);
                    } else {
                        var assessment = result.bounded();
                        if (window != null && window.status().equals("ESTIMATED_AVAILABILITY")
                                && assessment.status() != Status.INFEASIBLE) {
                            var reasons = new ArrayList<>(assessment.reasons());
                            reasons.add(new Reason("EXPECTED_END_UNVERIFIED",
                                    "This plan depends on your expected activity end, not confirmed completion."));
                            assessment = new VisitFeasibility(assessment.place(), Status.CONDITIONAL, assessment.visitStartsAt(),
                                    assessment.visitEndsAt(), assessment.availableVisitMinutes(), assessment.outbound(),
                                    assessment.returnPlan(), List.copyOf(reasons), assessment.explanation());
                        }
                        decisions.add(decision(result.id(), place, request, assessment.status().name(),
                                assessment.reasons().stream().map(Reason::code).toList()));
                        if (assessment.status() == Status.INFEASIBLE)
                            excluded++;
                        else
                            assessed.add(assessment);
                    }
                }
                index += batch.size();
                long good = isOpen
                        ? openAssessments.stream().filter(c -> c.suitability() == OpenEndedAssessment.Suitability.SUITABLE).count()
                        : assessed.stream().filter(c -> c.status() == Status.FEASIBLE).count();
                if (checked >= Math.max(1, initialEvaluationCount) && good >= Math.max(1, desiredFeasibleCount)) {
                    stopped = true;
                    stopReason = "INITIAL_OPTIONS_SUFFICIENT";
                }
            }
            for (; index < eligible.size(); index++) {
                var id = eligible.get(index);
                decisions.add(decision(id, facts.get(id), request, "UNASSESSED", List.of(stopReason)));
            }
            if (!widened && !stopped && widerRadius > searchRadius && googleBudget.remaining() >= 6 && Instant.now().isBefore(deadline)) {
                try {
                    var found = googleBudget.timed("widerDiscovery", () -> discover(request, widerRadius, departure, warnings));
                    found.forEach(p -> facts.put(p.id(), p));
                    poolIds = found.stream().map(com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate::id).toList();
                    widened = true;
                    coverageRadius = widerRadius;
                } catch (ProviderUnavailableException failure) {
                    // The provider's own wording is for the log only; the traveler gets a plain sentence.
                    LOG.warn("Wider place discovery failed (radius {} m, code {}): {}", widerRadius, failure.code(),
                            failure.getMessage());
                    warnings.add("Couldn't search a wider area right now \u2014 please try again in a minute.");
                    break;
                }
            } else
                break;
        }
        var ranking = googleBudget.timed("aiRanking", () -> rankWithNotes(assessed, request, tripId));
        if (ranking.status().equals("AI_UNAVAILABLE_DETERMINISTIC_ORDER"))
            warnings.add("AI ranking is unavailable; deterministic relevance/reputation/diversity order is shown.");
        if (!openEnded && resolution.next() != null && resolution.next().destination() == null)
            warnings.add("The next commitment destination is unresolved. Select its actual meeting/entry coordinates.");
        int remaining = (int) decisions.stream().filter(d -> d.stage().equals("UNASSESSED")).count();
        boolean canWiden = !widened && widerRadius > searchRadius;
        String progressStatus = "GOOGLE_CALL_BUDGET".equals(stopReason) ? "GOOGLE_CALL_BUDGET"
                : "REQUEST_TIME_BUDGET".equals(stopReason) ? "REQUEST_TIME_BUDGET"
                        : remaining > 0 ? "DEFERRED_CANDIDATES"
                                : checked == 0 || assessed.isEmpty() && openAssessments.isEmpty()
                                        ? (request.continuation() == null ? "NO_QUALIFYING_PLACES" : "NO_ADDITIONAL_QUALIFYING_PLACES")
                                        : "EVALUATED";
        if ("GOOGLE_CALL_BUDGET".equals(stopReason))
            warnings.add(googleBudget.stoppedMessage());
        if ("REQUEST_TIME_BUDGET".equals(stopReason))
            warnings.add("The request time budget was reached. Remaining places are deferred, not verified options.");
        if (request.continuation() != null && checked == 0)
            warnings.add(
                    "No additional qualifying places were evaluated. See candidate decisions for duplicate, relevance, route or budget "
                            + "exclusions.");
        var nextPage = new ExploreRequest.Continuation(
                decisions.stream().filter(d -> d.stage().equals("UNASSESSED")).map(ExploreResponse.CandidateDecision::id).toList(),
                coverageRadius, widened, schedule.revision(), request.windowContext(), request.journeyModes());
        if (remaining > 0)
            warnings.add(remaining
                    + " discovered places have not been evaluated. Explore more for additional choices; see candidate decisions for why "
                    + "each place was admitted or deferred.");
        if (canWiden)
            warnings.add("A wider " + request.mode().name().toLowerCase()
                    + " search is available after the shared local candidates. Wider places still require full route verification.");
        var openRanking = openEnded ? googleBudget.timed("aiRanking", () -> rankOpenWithNotes(openAssessments, request, tripId))
                : null;
        if (!googleBudget
                .timed("scheduleRevalidation",
                        () -> revalidateSchedule(tripId, request, commitmentContext.timeZoneClarifications(), Instant.now()))
                .revision().equals(schedule.revision()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "The itinerary changed while evaluating this opportunity. Refresh opportunities.");
        if (openEnded) {
            if (preference(request) == ExplorePreference.ANYTHING && !openRanking.ordered().isEmpty()
                    && openRanking.ordered().stream().filter(c -> c.suitability() == OpenEndedAssessment.Suitability.SUITABLE)
                            .map(c -> com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance.family(c.place())).distinct()
                            .count() < 2)
                warnings.add(
                        "Limited verified variety at this departure time. Other categories may be unverified, closed, unavailable or "
                                + "still unevaluated; no alternative experience is being invented.");
            if (openRanking.status().equals("AI_UNAVAILABLE_DETERMINISTIC_ORDER"))
                warnings.add("AI ranking is unavailable; deterministic relevance/reputation/diversity order is shown.");
            return new ExploreResponse(now, expiration(now, request, fresh), request.location(), fresh, null, "OPEN_ENDED",
                    openRanking.status(), List.copyOf(warnings), List.of(), List.of(), excluded, List.of(),
                    new ExploreResponse.Discovery(coverageRadius, discovered.size(), List.copyOf(evaluated), remaining, canWiden,
                            widerRadius, List.copyOf(decisions), nextPage, progressStatus, googleBudget.usage()),
                    openRanking.ordered()).withStart(startPlan).withModes(request.journeyModes());
        }
        Instant expires = expiration(now, request, fresh);
        Instant windowDeadline = window != null ? window.latestEnd() : resolution.next().requiredArrivalAt();
        if (windowDeadline.isBefore(expires))
            expires = windowDeadline;
        return new ExploreResponse(now, expires, request.location(), fresh, resolution.next(), resolution.status(), ranking.status(),
                List.copyOf(warnings),
                ranking.ordered().stream().filter(c -> c.status() == Status.FEASIBLE).toList(),
                ranking.ordered().stream().filter(c -> c.status() == Status.CONDITIONAL).toList(), excluded,
                resolution.destinationChoices(),
                new ExploreResponse.Discovery(coverageRadius, discovered.size(), List.copyOf(evaluated), remaining, canWiden, widerRadius,
                        List.copyOf(decisions), nextPage, progressStatus, googleBudget.usage()))
                .withStart(startPlan).withModes(request.journeyModes());
    }

    /** Finds nearby place candidates as one paid Google phase, planned for the chosen interest. */
    private List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate> discover(ExploreRequest request, int radiusMeters,
            Instant departure, List<String> warnings) {
        return discoverPaid(request, radiusMeters, departure, warnings);
    }

    /**
     * Asks Google for places near the traveler, and adds a warning when a category (such as local markets) is only loosely covered by
     * Google.
     */
    private List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate> discoverPaid(ExploreRequest request,
            int radiusMeters, Instant departure, List<String> warnings) {
        var origin = request.location().coordinates();
        var pool = new ArrayList<>(places.nearby(origin, preference(request), request.intent(), radiusMeters, 20));
        if (request.intent() == ExploreIntent.LOCAL_MARKETS) {
            warnings.add(
                    "Google may not classify every traditional bazaar. Only explicit, non-conflicting market evidence is admitted; All "
                            + "shopping provides broader browsing without claiming every shop is a market.");
        }
        if (preference(request) == ExplorePreference.ANYTHING && request.intent() == null) {
            var relevant = pool.stream().filter(p -> CandidateSelection.relevant(p, ExplorePreference.ANYTHING, null)).toList();
            var families = relevant.stream()
                    .collect(java.util.stream.Collectors.groupingBy(
                            com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance::family,
                            java.util.stream.Collectors.counting()));
            boolean narrow = families.size() < 3 || families.values().stream().anyMatch(n -> n > relevant.size() * .65);
            if (narrow && googleBudget.remaining() >= 7) {
                var represented = relevant.stream()
                        .filter(p -> !com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance.family(p)
                                .equals("SPIRITUAL_HERITAGE"))
                        .flatMap(p -> p.interests().stream()).collect(java.util.stream.Collectors.toSet());
                try {
                    pool.addAll(googleBudget.timed("diversification",
                            () -> places.nearbyAdditionalActivities(origin, radiusMeters, 20, represented)));
                } catch (ProviderUnavailableException failure) {
                    LOG.warn("Additional activity-category discovery failed (radius {} m, code {}): {}", radiusMeters,
                            failure.code(), failure.getMessage());
                    warnings.add("Additional activity-category discovery is incomplete because places couldn't be looked up "
                            + "right now. The returned pool may have limited variety.");
                }
            } else if (narrow)
                warnings.add(
                        "Discovery has limited category coverage; the remaining Google allowance cannot safely support another category "
                                + "lookup and route assessment.");
        }
        // Diversity before truncation, with no quota or invented category availability.
        return CandidateSelection.order(pool, origin, departure).stream().limit(20).toList();
    }

    private record Evaluation(String id, com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate place,
            VisitFeasibility bounded, OpenEndedAssessment open, String problem) {}

    /** Describes why a candidate place was admitted or left out, for the list of candidate decisions. */
    private ExploreResponse.CandidateDecision decision(String id,
            com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate place, ExploreRequest request, String stage,
            List<String> reasons) {
        var evidence = new ArrayList<>(reasons);
        if (place != null && CandidateSelection.rejection(place, preference(request), request.intent()) == null)
            evidence.add(
                    "PROVIDER_ACTIVITY_EVIDENCE_" + com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance.family(place));
        return new ExploreResponse.CandidateDecision(id, place == null ? id : place.name(), place == null ? null : place.primaryType(),
                place == null ? 0 : CandidateSelection.score(place, request.location().coordinates()), stage, List.copyOf(evidence),
                place == null ? List.of() : place.types());
    }

    /** Builds the response from the search results. */
    private ExploreResponse response(Instant now, ExploreRequest request, boolean fresh, CommitmentResolver.Resolution resolution,
            String ranking, List<String> warnings, List<VisitFeasibility> feasible, List<VisitFeasibility> conditional, int excluded) {
        return new ExploreResponse(now, expiration(now, request, fresh), request.location(), fresh, resolution.next(),
                resolution.status(), ranking, List.copyOf(warnings), feasible, conditional, excluded, resolution.destinationChoices())
                .withModes(request.journeyModes());
    }

    /**
     * The answer stays valid for five minutes, or until the location observation goes stale if that is sooner and the location is fresh.
     */
    private Instant expiration(Instant now, ExploreRequest request, boolean fresh) {
        Instant expires = now.plusSeconds(300);
        Instant observationExpires = request.location().observedAt().plusSeconds(locationMaxAge);
        return fresh && observationExpires.isBefore(expires) ? observationExpires : expires;
    }

    /**
     * The most Google route calls one candidate can need when the journey continues to a later booking: 2 on foot, 3 by
     * transit, 5 by car. Used to decide how many candidates still fit into the remaining call allowance.
     */
    private static int routeCallsPerCandidate(com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode mode) {
        return switch (mode) {
        case WALK -> 2;
        case TRANSIT -> 3;
        case DRIVE -> 5;
        };
    }

    /** The traveler's preference, or 'anything' when none was given. */
    private static ExplorePreference preference(ExploreRequest request) {
        return request.preference() == null ? ExplorePreference.ANYTHING : request.preference();
    }

    /** Refuses 'explore more' when the schedule, window or journey modes have changed since the first search. */
    static void validateContinuationContext(ExploreRequest request, String revision) {
        var continuation = request.continuation();
        if (continuation != null && (!revision.equals(continuation.scheduleRevision())
                || !Objects.equals(request.windowContext(), continuation.windowContext())
                || !Objects.equals(request.journeyModes(), continuation.journeyModes())))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "The participant schedule changed. Refresh before exploring more.");
    }

    /**
     * Checks the request: a traveler and mode, either an observed location or a saved origin place ID (not both), and consistent
     * continuation modes.
     */
    static void validate(ExploreRequest request) {
        if (request == null || request.userId() == null || request.userId() <= 0 || request.mode() == null) {
            throw new IllegalArgumentException("Traveler and travel mode are required");
        }
        if ((request.location() == null) == (request.originPlaceId() == null))
            throw new IllegalArgumentException("Provide either an observed location or a saved origin Place ID.");
        if (request.originPlaceId() != null && !request.originPlaceId().matches("[A-Za-z0-9_-]{1,255}"))
            throw new IllegalArgumentException("Invalid origin place identity");
        if (request.continuation() != null && !Objects.equals(request.journeyModes(), request.continuation().journeyModes()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "Journey modes changed or continuation predates per-leg modes. Start a fresh Discover.");
        if (request.startContext() != null && request.startContext().delayMinutes() != null
                && (request.startContext().delayMinutes() < 0 || request.startContext().delayMinutes() > 1440))
            throw new IllegalArgumentException("Start delay must be 0–1440 minutes.");
        if (request.intent() != null && request.intent().preference() != preference(request))
            throw new IllegalArgumentException("Selected intent does not belong to this activity preference");
        if (request.evaluatedPlaceIds() != null && (request.evaluatedPlaceIds().size() > 100
                || request.evaluatedPlaceIds().stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,255}"))))
            throw new IllegalArgumentException("Invalid evaluated place identities");
        if (request.minimumVisitMinutes() != null && (request.minimumVisitMinutes() < 1 || request.minimumVisitMinutes() > 1440)) {
            throw new IllegalArgumentException("Minimum visiting time must be between 1 and 1440 minutes");
        }
        if (request.scheduleTimeZone() != null && !request.scheduleTimeZone().isBlank())
            ZoneId.of(request.scheduleTimeZone());
        if (request.timeZoneClarifications() != null) {
            if (request.timeZoneClarifications().size() > 100)
                throw new IllegalArgumentException("Too many item timezone clarifications");
            Set<Long> ids = new HashSet<>();
            for (var clarification : request.timeZoneClarifications()) {
                if (clarification == null || clarification.itineraryItemId() == null || clarification.itineraryItemId() <= 0
                        || clarification.timeZone() == null || clarification.timeZone().isBlank()
                        || !ids.add(clarification.itineraryItemId()))
                    throw new IllegalArgumentException("Each timezone clarification needs a distinct itinerary item and IANA timezone");
                if (!ZoneId.getAvailableZoneIds().contains(clarification.timeZone()))
                    throw new IllegalArgumentException("Use an IANA timezone for this item, for example Europe/Rome");
                ZoneId.of(clarification.timeZone());
            }
        }
        if (request.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                && (request.opportunity() != null || request.commitmentOverride() != null))
            throw new IllegalArgumentException(
                    "Open-ended exploration does not accept commitment arrival settings or a bounded opportunity.");
        var continuation = request.continuation();
        if (continuation != null && (continuation.pendingPlaceIds() == null || continuation.pendingPlaceIds().size() > 40
                || continuation.pendingPlaceIds().stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,255}"))
                || new HashSet<>(continuation.pendingPlaceIds()).size() != continuation.pendingPlaceIds().size()
                || continuation.scheduleRevision() == null))
            throw new IllegalArgumentException("Invalid discovery continuation. Start a fresh search.");
        var override = request.commitmentOverride();
        if (override != null) {
            if (override.itineraryItemId() == null || override.itineraryItemId() <= 0)
                throw new IllegalArgumentException("Commitment override needs an itinerary item ID");
            if (override.placeId() != null && !override.placeId().matches("[A-Za-z0-9_-]{1,255}"))
                throw new IllegalArgumentException("Invalid selected place identity");
            if (override.placeId() != null && override.destination() != null)
                throw new IllegalArgumentException("Choose a place or explicit coordinates, not both");
            if (override.timeZone() != null && !override.timeZone().isBlank())
                ZoneId.of(override.timeZone());
            if (override.arrivalLeadMinutes() != null && (override.arrivalLeadMinutes() < 0 || override.arrivalLeadMinutes() > 1440)) {
                throw new IllegalArgumentException("Arrival margin must be between 0 and 1440 minutes");
            }
        }
    }
}
