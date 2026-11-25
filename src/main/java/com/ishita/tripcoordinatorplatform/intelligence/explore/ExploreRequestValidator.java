package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The checks on an explore request that need no place search, routing or database. */
final class ExploreRequestValidator {
    private ExploreRequestValidator() {}

    /** Fresh means recent, not from the future, and precise enough; a device fix must state its accuracy. */
    static boolean isFresh(LocationObservation location, Instant now, int maxAgeSeconds) {
        return location != null
                && !location.observedAt().isBefore(now.minusSeconds(maxAgeSeconds))
                && !location.observedAt().isAfter(now.plusSeconds(60))
                && (location.accuracyMeters() == null || location.accuracyMeters() <= 500)
                && (location.source() != LocationObservation.Source.DEVICE || location.accuracyMeters() != null);
    }

    static void validate(ExploreRequest request) {
        if (request == null || request.userId() == null || request.userId() <= 0 || request.mode() == null) {
            throw new IllegalArgumentException("Traveler and travel mode are required");
        }
        if ((request.location() == null) == (request.originPlaceId() == null))
            throw new IllegalArgumentException("Provide either an observed location or a saved origin Place ID.");
        if (request.originPlaceId() != null && !PlaceIds.isValid(request.originPlaceId()))
            throw new IllegalArgumentException("Invalid origin place identity");
        if (request.continuation() != null && !Objects.equals(request.journeyModes(), request.continuation().journeyModes()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Journey modes changed or continuation predates per-leg modes. Start a fresh Discover.");
        if (request.startContext() != null && request.startContext().delayMinutes() != null
                && (request.startContext().delayMinutes() < 0 || request.startContext().delayMinutes() > 1440))
            throw new IllegalArgumentException("Start delay must be 0–1440 minutes.");
        if (request.intent() != null && request.intent().preference() != request.effectivePreference())
            throw new IllegalArgumentException("Selected intent does not belong to this activity preference");
        if (request.evaluatedPlaceIds() != null && (request.evaluatedPlaceIds().size() > 100
                || !request.evaluatedPlaceIds().stream().allMatch(PlaceIds::isValid)))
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
                    throw new IllegalArgumentException("Use an IANA timezone for this item, in the form Area/City");
                ZoneId.of(clarification.timeZone());
            }
        }
        if (request.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                && (request.opportunity() != null || request.commitmentOverride() != null))
            throw new IllegalArgumentException(
                    "Open-ended exploration does not accept commitment arrival settings or a bounded opportunity.");
        var continuation = request.continuation();
        if (continuation != null && (continuation.pendingPlaceIds() == null || continuation.pendingPlaceIds().size() > 40
                || !continuation.pendingPlaceIds().stream().allMatch(PlaceIds::isValid)
                || new HashSet<>(continuation.pendingPlaceIds()).size() != continuation.pendingPlaceIds().size()
                || continuation.scheduleRevision() == null))
            throw new IllegalArgumentException("Invalid discovery continuation. Start a fresh search.");
        var override = request.commitmentOverride();
        if (override != null) {
            if (override.itineraryItemId() == null || override.itineraryItemId() <= 0)
                throw new IllegalArgumentException("Commitment override needs an itinerary item ID");
            if (override.placeId() != null && !PlaceIds.isValid(override.placeId()))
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

    static void validateContinuationContext(ExploreRequest request, String revision) {
        var continuation = request.continuation();
        if (continuation != null && (!revision.equals(continuation.scheduleRevision())
                || !Objects.equals(request.windowContext(), continuation.windowContext())
                || !Objects.equals(request.journeyModes(), continuation.journeyModes())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The participant schedule changed. Refresh before exploring more.");
    }

    static void checkSelectedWindow(ExploreRequest input, FreeTimeOpportunities.Opportunity selectedWindow) {
        ExplorationStartPlanner.validateContext(input, selectedWindow);
        var override = input.commitmentOverride();
        if (selectedWindow != null && override != null && (selectedWindow.constrainingCommitment() == null
                || !selectedWindow.constrainingCommitment().itineraryItemId().equals(override.itineraryItemId())))
            throw new IllegalArgumentException("Arrival settings must belong to the selected opportunity commitment.");
    }

    static Instant requestedDeparture(ExploreRequest input, FreeTimeOpportunities.Opportunity selectedWindow, Instant now) {
        Instant requestedDeparture = input.departureAt() == null
                ? (selectedWindow == null || selectedWindow.earliestStart().isBefore(now) ? now : selectedWindow.earliestStart())
                : input.departureAt();
        if (requestedDeparture.isBefore(now.minusSeconds(5))
                || (selectedWindow != null && (requestedDeparture.isBefore(selectedWindow.earliestStart())
                        || !requestedDeparture.isBefore(selectedWindow.latestEnd()))))
            throw new IllegalArgumentException("Departure must be current/future and within the selected opportunity.");
        return requestedDeparture;
    }

    static void checkRequestedStart(ExploreRequest input, FreeTimeOpportunities.Opportunity selectedWindow, Instant now) {
        var requestedStart = input.startContext() == null ? null : input.startContext().requestedAt();
        var earliestStart = selectedWindow == null || selectedWindow.earliestStart().isBefore(now) ? now : selectedWindow.earliestStart();
        if (requestedStart != null && (requestedStart.isBefore(earliestStart)
                || selectedWindow != null && !requestedStart.isBefore(selectedWindow.latestEnd())))
            throw new IllegalArgumentException("The requested start must be current/future and within the selected opportunity.");
    }

    static void checkFreeFromTime(ExploreRequest input, FreeTimeOpportunities.Snapshot snapshot, Instant requestedDeparture) {
        if (input.workflow() == ExploreRequest.Workflow.OPEN_ENDED)
            return;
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

    static void checkContinuation(ExploreRequest input, String scheduleRevision, int radius) {
        var continuation = input.continuation();
        validateContinuationContext(input, scheduleRevision);
        if (continuation != null && (continuation.radiusMeters() < 300 || continuation.radiusMeters() > switch (input.mode()) {
        case WALK -> radius * 2;
        case DRIVE -> radius * 5;
        case TRANSIT -> radius * 3;
        }))
            throw new IllegalArgumentException("Discovery coverage no longer matches these search inputs. Start a fresh search.");
    }

    static CommitmentContext commitmentContext(ExploreRequest input) {
        var override = input.commitmentOverride();
        var selection = override == null ? null : override.selection();
        return new CommitmentContext(input.userId(), input.scheduleTimeZone(), selection, timeZoneClarifications(input));
    }

    /** Call after {@link #validate}, which guarantees distinct items and real zone IDs. */
    static Map<Long, String> timeZoneClarifications(ExploreRequest input) {
        var zones = new TreeMap<Long, String>();
        if (input.timeZoneClarifications() == null) return zones;
        for (var clarification : input.timeZoneClarifications()) {
            String earlier = zones.put(clarification.itineraryItemId(), clarification.timeZone());
            if (earlier != null && !earlier.equals(clarification.timeZone()))
                throw new IllegalArgumentException("An itinerary item has two different timezone clarifications");
        }
        return zones;
    }

    static CommitmentContext selectedContext(ExploreRequest input, FreeTimeOpportunities.Opportunity selectedWindow,
            CommitmentContext commitmentContext) {
        return selectedWindow != null && selectedWindow.constrainingCommitment() != null && input.commitmentOverride() == null
                ? new CommitmentContext(input.userId(), null,
                        CommitmentContext.Selection.forItem(selectedWindow.constrainingCommitment().itineraryItemId()),
                        commitmentContext.timeZoneClarifications())
                : commitmentContext;
    }

    static boolean deviceCannotKnowStart(ExploreRequest request, Instant start, Instant now) {
        return start.isAfter(now.plusSeconds(300)) && request.location().source() == LocationObservation.Source.DEVICE;
    }
}
