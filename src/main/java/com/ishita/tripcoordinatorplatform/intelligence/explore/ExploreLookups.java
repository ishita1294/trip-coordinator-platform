package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.service.MeetingPointMemory;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** The endpoints around a search: the schedule bootstrap, commitment context, meeting-point and origin lookups, window preview. */
@Profile("!document-worker")
@Service
public class ExploreLookups {
    private static final Logger log = LoggerFactory.getLogger(ExploreLookups.class);
    private final CommitmentResolver commitments;
    private final PlacesProvider places;
    private final FeasibilityEngine feasibility;
    private final ExploreRequestGuard requestGuard;
    private final GoogleRequestBudget googleBudget;
    private final FreeTimeOpportunities opportunities;
    private final MeetingPointMemory meetingPoints;
    private final TripRepository tripRepository;

    public ExploreLookups(CommitmentResolver commitments, PlacesProvider places, FeasibilityEngine feasibility,
            ExploreRequestGuard requestGuard, GoogleRequestBudget googleBudget, FreeTimeOpportunities opportunities,
            MeetingPointMemory meetingPoints, TripRepository tripRepository) {
        this.commitments = commitments;
        this.places = places;
        this.feasibility = feasibility;
        this.requestGuard = requestGuard;
        this.googleBudget = googleBudget;
        this.opportunities = opportunities;
        this.meetingPoints = meetingPoints;
        this.tripRepository = tripRepository;
    }

    public record Bootstrap(FreeTimeOpportunities.Schedule schedule,
            CommitmentResolver.Resolution context, int startTimeSchemaVersion, List<Commitment> calendarCommitments) {
    }

    public Bootstrap bootstrap(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt) {
        return bootstrap(tripId, userId, clarifications, completedAt, Map.of());
    }

    public Bootstrap bootstrap(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt,
            Map<Long, Instant> expectedEnds) {
        if (userId == null || userId <= 0)
            throw new IllegalArgumentException("Traveler is required");
        Instant now = Instant.now();
        // Database only, so no paid-search slot is taken.
        googleBudget.begin("bootstrap");
        try {
            var snapshot = googleBudget.timed("scheduleRead",
                    () -> opportunities.snapshot(tripId, userId, clarifications, completedAt, expectedEnds, now));
            var inputs = new CommitmentContext(userId, null, null,
                    clarifications);
            var context = googleBudget.timed("commitmentResolution",
                    () -> commitments.previewScheduled(snapshot.commitments(), inputs, now, now.plusSeconds(20)));
            // Calendar visibility must not depend on whether the personal hours produce a window.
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

    public CommitmentResolver.Resolution context(Long tripId, Long userId, Long itemId, Long actorId) {
        return context(tripId, userId, itemId, actorId, null, Map.of());
    }

    public CommitmentResolver.Resolution context(Long tripId, Long userId, Long itemId, Long actorId,
            CommitmentContext.Selection selection,
            Map<Long, String> clarifications) {
        if (userId == null || userId <= 0)
            throw new IllegalArgumentException("Traveler is required");
        if (clarifications.size() > 100
                || clarifications.values().stream().anyMatch(z -> z == null || !ZoneId.getAvailableZoneIds().contains(z)))
            throw new IllegalArgumentException("Choose a valid IANA timezone.");
        if (selection != null && selection.timeZone() != null && !selection.timeZone().isBlank()
                && !ZoneId.getAvailableZoneIds().contains(selection.timeZone()))
            throw new IllegalArgumentException("Choose a valid IANA timezone.");
        if (selection != null && (selection.itineraryItemId() == null || !selection.itineraryItemId().equals(itemId)
                || (selection.arrivalLeadMinutes() != null
                        && (selection.arrivalLeadMinutes() < 0 || selection.arrivalLeadMinutes() > 1440))))
            throw new IllegalArgumentException("Invalid commitment confirmation.");
        Instant now = Instant.now();
        if (selection == null && itemId != null) {
            requestGuard.beginMeetingPointLookup(actorId, now);
            return resolveContext(tripId, userId, itemId, actorId, null, clarifications, now);
        }
        try (var permit = requestGuard.beginContext(tripId, actorId, userId, itemId, now)) {
            var context = resolveContext(tripId, userId, itemId, actorId, selection, clarifications, now);
            if (!context.status().equals("DESTINATION_LOOKUP_UNAVAILABLE"))
                permit.succeeded();
            return context;
        }
    }

    private CommitmentResolver.Resolution resolveContext(Long tripId, Long userId, Long itemId, Long actorId,
            CommitmentContext.Selection selection,
            Map<Long, String> clarifications, Instant now) {
        googleBudget.begin("context", actorId);
        try {
            var inputs = new CommitmentContext(userId, null,
                    selection == null && itemId != null ? CommitmentContext.Selection.forItem(itemId) : selection,
                    clarifications);
            var context = (itemId == null ? commitments.resolve(tripId, inputs, now, now.plusSeconds(20))
                    : commitments.resolveItem(tripId, inputs, itemId, now, now.plusSeconds(20)));
            rememberConfirmedMeetingPoint(tripId, itemId, selection, context);
            return context;
        } finally {
            googleBudget.end();
        }
    }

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

    public List<PlaceDestination> origins(Long tripId, Long travelerId,
            String query, Long actorId,
            Coordinates bias, Long originItemId, Long nextItemId) {
        if (query == null || query.trim().length() < 2 || query.length() > 160)
            throw new IllegalArgumentException("Enter a place name or address (2–160 characters).");
        String text = query.trim();
        // A text search returns candidates, not a verified departure location.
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

    /** Only the ID is kept; the position comes back fresh each time. Has its own allowance, apart from the search limits. */
    public PlaceDestination originPlace(Long tripId, Long travelerId,
            String placeId, Long actorId) {
        if (!PlaceIds.isValid(placeId))
            throw new IllegalArgumentException("That is not a valid place ID.");
        requestGuard.beginOriginLookup(actorId, Instant.now());
        return verifiedPlace(placeId, actorId);
    }

    /** Names for several places at once: the account's origin-lookup allowance is spent once, each place is still a counted Google call. */
    public Map<String, PlaceDestination> originPlaces(Long actorId, List<String> placeIds) {
        if (placeIds.isEmpty())
            return Map.of();
        requestGuard.beginOriginLookup(actorId, Instant.now());
        var found = new LinkedHashMap<String, PlaceDestination>();
        for (var placeId : placeIds) {
            try {
                found.put(placeId, verifiedPlace(placeId, actorId));
            } catch (ProviderUnavailableException | IllegalArgumentException skipped) {
                // Left out, so the chat keeps its fallback label for this place.
            }
        }
        if (found.size() < placeIds.size())
            log.warn("Place names found for {} of {} saved places", found.size(), placeIds.size());
        return found;
    }

    private PlaceDestination verifiedPlace(String placeId, Long actorId) {
        googleBudget.begin("origin", actorId);
        try {
            var place = places.destination(placeId);
            if (!PlaceDestination.isVerified(place, placeId))
                throw new ProviderUnavailableException("The remembered starting place could not be verified.");
            return place;
        } finally {
            googleBudget.end();
        }
    }

    FreeTimeOpportunities.Snapshot scheduleSnapshot(Long tripId,
            ExploreRequest request, Map<Long, String> clarifications, Instant now) {
        var selected = request.opportunity();
        return opportunities.snapshot(tripId, request.userId(), clarifications, completedAt(selected), expectedEnds(selected), now);
    }

    /** Both are empty when no window was selected. */
    static Map<Long, Instant> completedAt(FreeTimeOpportunities.Selection selected) {
        return selected == null ? Map.of() : selected.completedAt();
    }

    static Map<Long, Instant> expectedEnds(FreeTimeOpportunities.Selection selected) {
        return selected == null ? Map.of() : selected.expectedEnds();
    }

    public record WindowPreview(String revision, Long directTravelSeconds, Long discretionaryMinutes, String status,
            List<String> warnings, Instant assessedAt, Instant expiresAt, ExplorationStartPlanner.Plan explorationStart,
            ExploreRequest.JourneyModes journeyModes) {}

    private static WindowPreview preview(String revision, Long directTravelSeconds, Long discretionaryMinutes, String status,
            List<String> warnings, ExplorationStartPlanner.Plan start, ExploreRequest.JourneyModes modes) {
        Instant assessedAt = Instant.now();
        return new WindowPreview(revision, directTravelSeconds, discretionaryMinutes, status, warnings, assessedAt,
                assessedAt.plusSeconds(300), start, modes);
    }

    public WindowPreview windowPreview(Long tripId, ExploreRequest input, Long actorId) {
        ExploreRequestValidator.validate(input);
        if (input.opportunity() == null)
            throw new IllegalArgumentException("Select a detected selectedWindow.");
        Instant now = Instant.now();
        var clarifications = ExploreRequestValidator.timeZoneClarifications(input);
        var snapshot = scheduleSnapshot(tripId, input, clarifications, now);
        var selectedWindow = opportunities.require(snapshot.schedule(), input.opportunity());
        ExploreRequestValidator.validateContinuationContext(input, snapshot.schedule().revision());
        Instant requested = selectedWindow.earliestStart().isAfter(now) ? selectedWindow.earliestStart() : now;
        if (input.departureAt() != null && input.departureAt().isAfter(requested))
            requested = input.departureAt();
        final Instant requestedStart = requested;
        if (!requested.isBefore(selectedWindow.latestEnd()))
            throw new IllegalArgumentException("This window has ended.");
        ExploreRequestValidator.checkRequestedStart(input, selectedWindow, now);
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
                    Long itemId = window.constrainingCommitment().itineraryItemId();
                    var selection = override == null ? CommitmentContext.Selection.forItem(itemId) : override.selection();
                    resolution = commitments.resolveScheduled(snapshot.commitmentsWithId(itemId),
                            new CommitmentContext(request.userId(), null, selection, clarifications),
                            requestedStart, now.plusSeconds(20));
                    if (!resolution.status().equals("READY"))
                        return preview(snapshot.schedule().revision(), null, null, "PROVISIONAL", resolution.warnings(), null,
                                request.journeyModes());
                }
                final Instant arrivalDeadline = resolution == null ? window.latestEnd()
                        : resolution.next().requiredArrivalAt().isBefore(window.latestEnd()) ? resolution.next().requiredArrivalAt()
                                : window.latestEnd();
                var start = googleBudget.timed("repositioning",
                        () -> ExplorationStartPlanner.calculate(request, window, request.mode(), requestedStart, now, arrivalDeadline,
                                (from, to, mode, time, arrival) -> feasibility.directRoute(from, to, mode, time)));
                if (!start.status().equals("READY"))
                    return preview(snapshot.schedule().revision(), null, null,
                            start.status().equals("INFEASIBLE") ? "NO_DISCRETIONARY_TIME" : "PROVISIONAL", start.warnings(), start,
                            request.journeyModes());
                Long seconds = 0L;
                if (resolution != null && resolution.next().hasLocation()) {
                    final var next = resolution.next();
                    var route = feasibility.directRoute(request.location().coordinates(), next.destination(),
                            request.effectiveOnwardMode(request.mode()), start.explorationAt());
                    if (route.isEmpty())
                        return preview(snapshot.schedule().revision(), null, null, "PROVISIONAL",
                                List.of("Direct travel is unavailable for this mode."), start, request.journeyModes());
                    if (!route.get().warnings().isEmpty())
                        return preview(snapshot.schedule().revision(), null, null, "PROVISIONAL", route.get().warnings(), start,
                                request.journeyModes());
                    seconds = Duration.between(start.explorationAt(), route.get().arrivalAt()).toSeconds();
                }
                var latest = revalidateSchedule(tripId, request, clarifications, Instant.now());
                if (!latest.revision().equals(snapshot.schedule().revision()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Schedule changed during the preview.");
                long discretionary = Duration.between(start.explorationAt(),
                        resolution == null ? window.latestEnd()
                                : window.latestEnd().isBefore(resolution.next().requiredArrivalAt().minusSeconds(seconds))
                                        ? window.latestEnd()
                                        : resolution.next().requiredArrivalAt().minusSeconds(seconds))
                        .toMinutes();
                permit.succeeded();
                return preview(snapshot.schedule().revision(), seconds, Math.max(0, discretionary),
                        discretionary <= 0 ? "NO_DISCRETIONARY_TIME" : "ESTIMATE", window.reasons(), start, request.journeyModes());
            } finally {
                googleBudget.end();
            }
        }
    }

    /** Only the place ID is kept; nothing for typed coordinates or a failed confirmation. */
    private void rememberConfirmedMeetingPoint(Long tripId, Long itemId,
        CommitmentContext.Selection selection,
            CommitmentResolver.Resolution resolution) {
        if (selection == null || itemId == null || !"READY".equals(resolution.status())) return;
        meetingPoints.remember(tripId, itemId, selection.placeId());
    }

    String travellerNotes(Long tripId) {
        return tripRepository.findById(tripId).map(t -> t.getTripNotes()).orElse(null);
    }

    FreeTimeOpportunities.Schedule revalidateSchedule(Long tripId,
            ExploreRequest request, Map<Long, String> clarifications, Instant now) {
        var selected = request.opportunity();
        return opportunities.read(tripId, request.userId(), clarifications, completedAt(selected), expectedEnds(selected), now);
    }
}
