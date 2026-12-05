package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Instant;
import java.util.List;

/** userId selects a trip traveler, never the authenticated actor or capacity identity. */
public record ExploreRequest(Long userId, LocationObservation location, TravelMode mode, ExplorePreference preference,
        Integer minimumVisitMinutes, String scheduleTimeZone, CommitmentOverride commitmentOverride,
        List<TimeZoneClarification> timeZoneClarifications, List<String> evaluatedPlaceIds, ExploreIntent intent,
        FreeTimeOpportunities.Selection opportunity, Instant departureAt, Workflow workflow, Continuation continuation,
        StartContext startContext, TravelMode repositioningMode, TravelMode onwardMode, String originPlaceId) {

    public enum Workflow { AUTO, COMMITMENT_AWARE, OPEN_ENDED }

    public record JourneyModes(TravelMode repositioning, TravelMode exploration, TravelMode onward) {}

    public record StartContext(Long precedingItemId, LocationObservation endingLocation, Integer delayMinutes, Instant requestedAt,
            EndpointReference endpointReference) {}

    public record EndpointReference(Long reservationId, String placeId, long version) {}

    public record Continuation(List<String> pendingPlaceIds, int radiusMeters, boolean widened, String scheduleRevision,
            String windowContext, JourneyModes journeyModes) {}

    public record TimeZoneClarification(Long itineraryItemId, String timeZone) {}

    // Explicit traveler context only; never writes authoritative booking/itinerary records.
    public record CommitmentOverride(Long itineraryItemId, Coordinates destination, String timeZone, Integer arrivalLeadMinutes,
            String placeId) {
        public CommitmentContext.Selection selection() {
            return new CommitmentContext.Selection(itineraryItemId, destination, timeZone, arrivalLeadMinutes, placeId);
        }
    }

    public TravelMode effectiveRepositioningMode(TravelMode main) {
        return repositioningMode == null ? main : repositioningMode;
    }

    public TravelMode effectiveOnwardMode(TravelMode main) {
        return onwardMode == null ? main : onwardMode;
    }

    public JourneyModes journeyModes() {
        return new JourneyModes(effectiveRepositioningMode(mode), mode, effectiveOnwardMode(mode));
    }

    public String windowContext() {
        return opportunity == null ? null : opportunity.id();
    }

    public ExplorePreference effectivePreference() {
        return preference == null ? ExplorePreference.ANYTHING : preference;
    }

    /** The place the traveller started from has been looked up, so the saved place ID is no longer needed. */
    ExploreRequest withResolvedOrigin(LocationObservation observation) {
        return new ExploreRequest(userId, observation, mode, preference, minimumVisitMinutes, scheduleTimeZone, commitmentOverride,
                timeZoneClarifications, evaluatedPlaceIds, intent, opportunity, departureAt, workflow, continuation, startContext,
                repositioningMode, onwardMode, null);
    }

    public ExploreRequest withPreference(ExplorePreference choice) {
        return new ExploreRequest(userId, location, mode, choice, minimumVisitMinutes, scheduleTimeZone, commitmentOverride,
                timeZoneClarifications, evaluatedPlaceIds, intent, opportunity, departureAt, workflow, continuation, startContext,
                repositioningMode, onwardMode, originPlaceId);
    }

    /** Places the traveller has already been shown, so Explore leaves them out like a "show more" search does. */
    public ExploreRequest withEvaluatedPlaceIds(List<String> placeIds) {
        return new ExploreRequest(userId, location, mode, preference, minimumVisitMinutes, scheduleTimeZone, commitmentOverride,
                timeZoneClarifications, placeIds, intent, opportunity, departureAt, workflow, continuation, startContext,
                repositioningMode, onwardMode, originPlaceId);
    }

    public ExploreRequest withModeOverrides(TravelMode repositioning, TravelMode onward) {
        return new ExploreRequest(userId, location, mode, preference, minimumVisitMinutes, scheduleTimeZone, commitmentOverride,
                timeZoneClarifications, evaluatedPlaceIds, intent, opportunity, departureAt, workflow, continuation, startContext,
                repositioning, onward, originPlaceId);
    }

    public ExploreRequest withRequestedStart(Instant instant) {
        var context = startContext == null
                ? new StartContext(null, null, 0, instant, null)
                : new StartContext(startContext.precedingItemId(), startContext.endingLocation(), startContext.delayMinutes(),
                        instant, startContext.endpointReference());
        return new ExploreRequest(userId, location, mode, preference, minimumVisitMinutes, scheduleTimeZone, commitmentOverride,
                timeZoneClarifications, evaluatedPlaceIds, intent, opportunity, departureAt, workflow, continuation, context,
                repositioningMode, onwardMode, originPlaceId);
    }
}
