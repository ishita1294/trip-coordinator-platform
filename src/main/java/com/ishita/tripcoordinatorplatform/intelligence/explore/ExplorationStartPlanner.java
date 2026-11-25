package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentReader;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RoutingProvider;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public final class ExplorationStartPlanner {
    private static final int LOCATION_MAX_AGE_SECONDS = 300;

    public record Plan(Instant departureAt, Instant arrivalAt, Instant explorationAt, RouteEstimate repositioning,
                       int delayMinutes, String status, List<String> warnings) {
        @JsonProperty
        public Instant earliestAt() {
            return arrivalAt == null ? null : arrivalAt.plusSeconds(delayMinutes * 60L);
        }
    }

    private record Start(Coordinates from, String problem) {
        static Start at(Coordinates from) {
            return new Start(from, null);
        }

        static Start stop(String problem) {
            return new Start(null, problem);
        }
    }

    private record Move(RouteEstimate route, Instant arrival, String problem) {
        static Move stop(String problem) {
            return new Move(null, null, problem);
        }
    }

    private ExplorationStartPlanner() {}

    public static Plan calculate(ExploreRequest request, FreeTimeOpportunities.Opportunity window, TravelMode mode,
                                 Instant requestedStart, Instant now, Instant arrivalDeadline, FeasibilityEngine feasibility) {
        RoutingProvider direct = (from, to, travelMode, departure, arrival) -> feasibility.directRoute(from, to, travelMode, departure);
        return calculate(request, window, mode, requestedStart, now, arrivalDeadline, direct);
    }

    public static Plan calculate(ExploreRequest request, FreeTimeOpportunities.Opportunity window, TravelMode mode,
                                 Instant requestedStart, Instant now, Instant arrivalDeadline, RoutingProvider routes) {
        return calculate(request, window, mode, requestedStart, now, arrivalDeadline, routes, false);
    }

    /** The day start only limits when a visit may begin; it does not hold the traveller back. */
    public static Plan calculateForTimedVisits(ExploreRequest request, FreeTimeOpportunities.Opportunity window, TravelMode mode,
                                               Instant now, Instant arrivalDeadline, RoutingProvider routes) {
        return calculate(request, window, mode, null, now, arrivalDeadline, routes, true);
    }

    static Instant earliestSetOff(FreeTimeOpportunities.Opportunity window, Instant now) {
        var previous = window == null || window.before() == null ? null : window.before().end();
        return previous != null && previous.isAfter(now) ? previous : now;
    }

    private static Plan calculate(ExploreRequest request, FreeTimeOpportunities.Opportunity window, TravelMode mode,
                                  Instant requestedStart, Instant now, Instant arrivalDeadline, RoutingProvider routes,
                                  boolean timedVisits) {
        var context = request.startContext();
        int delay = context == null || context.delayMinutes() == null ? 0 : context.delayMinutes();
        validateContext(request, window);
        Instant boundary = window == null ? now : window.earliestStart();
        Instant leave = timedVisits ? earliestSetOff(window, now) : boundary.isAfter(now) ? boundary : now;
        Start start = findStart(request, window, now, leave);
        if (start.problem() != null) return unknown(delay, start.problem());
        Move move = moveToStart(request, start.from(), request.effectiveRepositioningMode(mode), leave, routes);
        if (move.problem() != null) return unknown(delay, move.problem());
        Instant explicit = context == null || timedVisits ? null : context.requestedAt();
        return chooseTime(explicit, requestedStart, arrivalDeadline, leave, move, delay);
    }

    private static Start findStart(ExploreRequest request, FreeTimeOpportunities.Opportunity window, Instant now, Instant leave) {
        var location = request.location();
        var context = request.startContext();
        var ending = context == null ? null : context.endingLocation();
        boolean device = location.source() == LocationObservation.Source.DEVICE;
        if (device && (!isFresh(location, now) || leave.isAfter(now.plusSeconds(LOCATION_MAX_AGE_SECONDS))))
            return Start.stop("Confirm your planned starting point; a future or stale device position is not departure evidence.");
        if (isUnderway(window, now)) return underwayStart(location, ending, now);
        if (window != null && window.before() != null) return afterPrecedingActivity(request, window, now, leave);
        return Start.at(location.coordinates());
    }

    private static Start underwayStart(LocationObservation location, LocationObservation ending, Instant now) {
        if (location.source() == LocationObservation.Source.DEVICE && isFresh(location, now))
            return Start.at(location.coordinates());
        if (ending != null && ending.source() == LocationObservation.Source.DEVICE && isFresh(ending, now))
            return Start.at(ending.coordinates());
        return Start.stop("This window is underway. Refresh your current location before calculating travel to a different "
                + "starting point.");
    }

    private static Start afterPrecedingActivity(ExploreRequest request, FreeTimeOpportunities.Opportunity window, Instant now,
                                                Instant leave) {
        var before = window.before();
        Start saved = fromSavedEnding(before.endingEvidence());
        if (saved != null) return saved;
        var context = request.startContext();
        var ending = context == null ? null : context.endingLocation();
        if (ending != null) return fromReportedEnding(context, ending, now, leave);
        if (before.flight()) return unresolved();
        Coordinates from = before.coordinates();
        if (before.originRequiresConfirmation() && from != null && !from.equals(request.location().coordinates()))
            return Start.stop("Confirm where the preceding activity ends before choosing a different starting point.");
        return from == null ? unresolved() : Start.at(from);
    }

    /** Server evidence is authoritative; client coordinates are not an endpoint identity. Null when there is none. */
    private static Start fromSavedEnding(CommitmentReader.EndingEvidence saved) {
        if (saved == null || saved.reservationId() == null) return null;
        if (!saved.confirmed())
            return Start.stop("Confirm and save where the preceding activity ends before calculating exploration travel.");
        if (saved.coordinates() == null)
            return Start.stop("The activity ending location is saved, but its geographic location must be resolved before "
                    + "calculating exploration travel.");
        return Start.at(saved.coordinates());
    }

    private static Start fromReportedEnding(ExploreRequest.StartContext context, LocationObservation ending, Instant now,
                                            Instant leave) {
        boolean deviceTooLate = ending.source() == LocationObservation.Source.DEVICE
                && leave.isAfter(now.plusSeconds(LOCATION_MAX_AGE_SECONDS));
        if (context.precedingItemId() == null || !isFresh(ending, now) || deviceTooLate)
            return Start.stop("Confirm the preceding activity’s ending location before calculating your start.");
        return ending.coordinates() == null ? unresolved() : Start.at(ending.coordinates());
    }

    private static Start unresolved() {
        return Start.stop("The preceding activity’s ending location is unresolved; no travel or start time was invented.");
    }

    private static Move moveToStart(ExploreRequest request, Coordinates from, TravelMode mode, Instant leave,
                                    RoutingProvider routes) {
        Coordinates to = request.location().coordinates();
        if (from.equals(to)) return new Move(null, leave, null);
        var route = routes.route(from, to, mode, leave, null);
        if (route.isEmpty()) return Move.stop("No route to the selected starting point is available in this travel mode.");
        var found = route.get();
        if (found.departureAt().isBefore(leave) || found.arrivalAt().isBefore(found.departureAt()) || !found.warnings().isEmpty())
            return Move.stop("Travel to the starting point has unresolved timing or route warnings.");
        return new Move(found, found.arrivalAt(), null);
    }

    private static Plan chooseTime(Instant explicit, Instant requestedStart, Instant arrivalDeadline, Instant leave, Move move,
                                   int delay) {
        Instant explore = move.arrival().plusSeconds(delay * 60L);
        if (explicit != null && explicit.isBefore(explore))
            return new Plan(leave, move.arrival(), explicit, move.route(), delay, "INFEASIBLE",
                    List.of("Your requested start is earlier than you can reach the starting point. Choose a time at or after "
                            + "the earliest feasible start."));
        if (explicit != null) explore = explicit;
        else if (requestedStart != null && requestedStart.isAfter(explore)) explore = requestedStart;
        boolean fits = arrivalDeadline == null || explore.isBefore(arrivalDeadline);
        List<String> warnings = fits ? List.of()
                : List.of("Travel to the starting point and the delay leave no time before the required arrival deadline.");
        return new Plan(leave, move.arrival(), explore, move.route(), delay, fits ? "READY" : "INFEASIBLE", warnings);
    }

    static void validateContext(ExploreRequest request, FreeTimeOpportunities.Opportunity window) {
        var context = request.startContext();
        if (context == null) return;
        if (context.delayMinutes() != null && (context.delayMinutes() < 0 || context.delayMinutes() > 1440))
            throw new IllegalArgumentException("Start delay must be 0–1440 minutes.");
        boolean hasPreceding = window != null && window.before() != null;
        if (context.precedingItemId() != null
                && (!hasPreceding || !context.precedingItemId().equals(window.before().itineraryItemId())))
            throw new IllegalArgumentException("Ending location must belong to this window’s preceding activity.");
        var reference = context.endpointReference();
        if (reference != null) {
            var saved = hasPreceding ? window.before().endingEvidence() : null;
            if (saved == null || !Objects.equals(reference.reservationId(), saved.reservationId())
                    || !Objects.equals(reference.placeId(), saved.placeId()) || reference.version() != saved.version())
                throw new IllegalArgumentException("The confirmed activity endpoint changed. Refresh the selected window.");
        }
        // Requests from older clients are fenced by the selected opportunity revision, which includes endpoint identity/version.
    }

    private static boolean isUnderway(FreeTimeOpportunities.Opportunity window, Instant now) {
        return window != null && window.before() != null && !window.earliestStart().isAfter(now.plusSeconds(5))
                && window.before().end() != null && window.before().end().isBefore(now.minusSeconds(5));
    }

    static boolean hasTrustedUnderwayOrigin(ExploreRequest request, FreeTimeOpportunities.Opportunity window, Instant now) {
        if (!isUnderway(window, now)) return false;
        if (request.location().source() == LocationObservation.Source.DEVICE) return isFresh(request.location(), now);
        var ending = request.startContext() == null ? null : request.startContext().endingLocation();
        return ending != null && ending.source() == LocationObservation.Source.DEVICE && isFresh(ending, now);
    }

    public static void requireReady(Plan plan) {
        if (plan.status().equals("INFEASIBLE")) throw new IllegalArgumentException(plan.warnings().getFirst());
        if (!plan.status().equals("READY")) throw new ProviderUnavailableException(plan.warnings().getFirst());
    }

    private static boolean isFresh(LocationObservation observation, Instant now) {
        return ExploreRequestValidator.isFresh(observation, now, LOCATION_MAX_AGE_SECONDS);
    }

    private static Plan unknown(int delay, String reason) {
        return new Plan(null, null, null, null, delay, "UNVERIFIED", List.of(reason));
    }
}
