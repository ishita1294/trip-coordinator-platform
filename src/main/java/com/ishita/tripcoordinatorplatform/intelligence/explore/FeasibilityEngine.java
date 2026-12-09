package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance;
import com.ishita.tripcoordinatorplatform.intelligence.places.AreaTypes;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.planning.ExplanationKind;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility.Reason;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility.Status;
import com.ishita.tripcoordinatorplatform.intelligence.routing.DeparturePlanner;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RoutingProvider;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Profile("!document-worker")
@Service
public class FeasibilityEngine {
    private final RoutingProvider routes;
    private final DeparturePlanner departures;

    public FeasibilityEngine(RoutingProvider routes, DeparturePlanner departures) {
        this.routes = routes;
        this.departures = departures;
    }

    public VisitFeasibility assess(PlaceCandidate place, LocationObservation location, boolean fresh, TravelMode mode,
            TravelMode onwardMode,
            Commitment commitment, Integer minimumMinutes, Instant now, Instant requestDeadline, Instant visitCutoff) {
        // No travel to check: the visit just has to end by the plan's start or the window's end, whichever is first.
        if (!commitment.hasLocation()) {
            var latestEnd = visitCutoff == null || commitment.requiredArrivalAt().isBefore(visitCutoff)
                    ? commitment.requiredArrivalAt() : visitCutoff;
            return assessWithoutNextCommitment(place, location, fresh, mode, minimumMinutes, now, latestEnd, requestDeadline);
        }
        var assessment = new Assessment();
        if (!fresh)
            assessment.reasons.add(new Reason("LOCATION_STALE_OR_IMPRECISE", "Update your location before relying on these routes."));
        try {
            requireBudget(requestDeadline);
            var route = routes.route(location.coordinates(), place.coordinates(), mode, now, null);
            if (route.isEmpty()) {
                assessment.reasons.add(new Reason("OUTBOUND_ROUTE_UNKNOWN",
                        "No route was returned for the requested mode; no alternative mode was substituted."));
            } else {
                assessment.outbound = route.get();
                assessment.start = assessment.outbound.arrivalAt();
                if (!assessment.outbound.warnings().isEmpty())
                    assessment.reasons.add(new Reason("ROUTE_WARNING", "Review the provider's route warnings."));
                if (!assessment.start.isBefore(commitment.requiredArrivalAt())) {
                    assessment.violation = true;
                    assessment.reasons.add(new Reason("ARRIVAL_DEADLINE_MISSED",
                            "Reaching this place would already miss the commitment arrival deadline."));
                } else {
                    assessReturnAndWindow(assessment, place, commitment, onwardMode, minimumMinutes, requestDeadline, visitCutoff);
                }
            }
        } catch (ProviderUnavailableException exception) {
            assessment.reasons.add(new Reason("ROUTING_PROVIDER_UNAVAILABLE", exception.getMessage()));
        }
        if (place.admissionRequiresVerification())
            assessment.reasons.add(
                    new Reason("ADMISSION_UNVERIFIED", "Opening hours do not establish ticket/entry availability. Verify with the venue."));
        Status status = assessment.violation ? Status.INFEASIBLE : fits(assessment.reasons, place) ? Status.FEASIBLE : Status.CONDITIONAL;
        String explanation = ActivityRelevance.evidence(place);
        return new VisitFeasibility(place, status, assessment.start, assessment.end, assessment.minutes, assessment.outbound,
                assessment.plan, List.copyOf(assessment.reasons),
                explanation, ExplanationKind.ACTIVITY_SENTENCE);
    }

    private static final class Assessment {
        final List<Reason> reasons = new ArrayList<>();
        RouteEstimate outbound;
        DeparturePlanner.DeparturePlan plan;
        Instant start;
        Instant end;
        Long minutes;
        boolean violation;
    }

    private void assessReturnAndWindow(Assessment assessment, PlaceCandidate place, Commitment commitment, TravelMode onwardMode,
            Integer minimumMinutes, Instant requestDeadline, Instant visitCutoff) {
        var planned = departures.latestDeparture(place.coordinates(), commitment.destination(), onwardMode,
                assessment.start, commitment.requiredArrivalAt(), requestDeadline);
        if (planned.isEmpty()) {
            assessment.reasons.add(new Reason("RETURN_ROUTE_UNKNOWN", "No return route in the requested mode could be established."));
            return;
        }
        assessment.plan = planned.get();
        assessment.end = assessment.plan.latestDepartureAt();
        checkReturnTiming(assessment);
        applyDailyCutoff(assessment, visitCutoff);
        clipToOpeningHours(assessment, place);
        recheckReturnAtFinalDeparture(assessment, place, commitment, onwardMode, requestDeadline);
        checkMinimumDuration(assessment, place, minimumMinutes);
    }

    private static void checkReturnTiming(Assessment assessment) {
        if (!assessment.plan.timingVerified())
            assessment.reasons.add(new Reason("RETURN_TIMING_UNVERIFIED",
                    "The departure-dependent return timing could not be verified within the bounded routing requests."));
        if (!assessment.plan.route().warnings().isEmpty())
            assessment.reasons.add(new Reason("RETURN_ROUTE_WARNING", "Review return-route warnings."));
        if (assessment.plan.timingVerified() && !assessment.end.isAfter(assessment.start)) {
            assessment.violation = true;
            assessment.reasons.add(new Reason("NO_VISITING_WINDOW", "Travel leaves no positive visiting window."));
        }
    }

    private static void applyDailyCutoff(Assessment assessment, Instant visitCutoff) {
        // Day end limits visiting, not arrival at an invented accommodation.
        if (visitCutoff != null && visitCutoff.isBefore(assessment.end))
            assessment.end = visitCutoff;
        if (!assessment.end.isAfter(assessment.start)) {
            assessment.violation = true;
            assessment.reasons.add(new Reason("DAILY_CUTOFF_REACHED", "Travel leaves no visit before your exploration day ends."));
        }
    }

    private static void clipToOpeningHours(Assessment assessment, PlaceCandidate place) {
        if (place.hours() == null) {
            if (!AreaTypes.hasNoHoursOrTicket(place))
                assessment.reasons.add(new Reason("OPENING_HOURS_UNKNOWN",
                        "Date-specific opening hours or timezone could not be verified."));
        } else if (assessment.start.isBefore(place.hours().coverageStart()) || !assessment.start.isBefore(place.hours().coverageEnd())) {
            assessment.reasons.add(new Reason("OPENING_HOURS_OUTSIDE_COVERAGE",
                    "The proposed visit is outside the returned opening-hours coverage."));
        } else {
            Instant bestStart = null, bestEnd = null;
            for (var interval : place.hours().intervals()) {
                Instant opens = assessment.start.isAfter(interval.opensAt()) ? assessment.start : interval.opensAt();
                Instant closes = assessment.end.isBefore(interval.closesAt()) ? assessment.end : interval.closesAt();
                if (closes.isAfter(opens) && (bestStart == null
                        || Duration.between(opens, closes).compareTo(Duration.between(bestStart, bestEnd)) > 0)) {
                    bestStart = opens;
                    bestEnd = closes;
                }
            }
            if (bestStart == null) {
                if (assessment.end.isAfter(place.hours().coverageEnd())) {
                    assessment.reasons.add(new Reason("OPENING_HOURS_OUTSIDE_COVERAGE",
                            "Hours do not cover the entire possible window; later openings are unknown."));
                } else if (assessment.plan.timingVerified()) {
                    assessment.violation = true;
                    assessment.reasons.add(new Reason("CLOSED_DURING_WINDOW",
                            "Published hours provide no open interval before the required departure."));
                } else {
                    assessment.reasons.add(new Reason("OPEN_WINDOW_UNVERIFIED",
                            "An opening window cannot be established until return timing is known."));
                }
            } else {
                assessment.start = bestStart;
                assessment.end = bestEnd;
                if (assessment.end.isAfter(place.hours().coverageEnd()))
                    assessment.reasons.add(
                            new Reason("OPENING_HOURS_OUTSIDE_COVERAGE", "Opening-hour coverage ends before this window."));
            }
        }
    }

    private void recheckReturnAtFinalDeparture(Assessment assessment, PlaceCandidate place, Commitment commitment, TravelMode onwardMode,
            Instant requestDeadline) {
        // Recheck once at the final departure after both the daily cutoff and hours clipping.
        if (!(assessment.end.isAfter(assessment.start) && assessment.end.isBefore(assessment.plan.latestDepartureAt())))
            return;
        if (onwardMode == TravelMode.WALK) {
            var previous = assessment.plan.route();
            var shifted = new RouteEstimate(onwardMode, assessment.end,
                    assessment.end.plus(Duration.between(previous.departureAt(), previous.arrivalAt())), previous.distanceMeters(),
                    previous.warnings(), previous.attributions());
            assessment.plan = new DeparturePlanner.DeparturePlan(1, Instant.now(), Instant.now().plusSeconds(300), assessment.end,
                    commitment.requiredArrivalAt(), shifted, true);
        } else {
            requireBudget(requestDeadline);
            var earlier = routes.route(place.coordinates(), commitment.destination(), onwardMode, assessment.end, null);
            if (earlier.isEmpty())
                assessment.reasons.add(new Reason("EARLIER_RETURN_UNVERIFIED",
                        "Onward travel at the daily cutoff or closing time needs verification."));
            else {
                assessment.plan = new DeparturePlanner.DeparturePlan(1, Instant.now(), Instant.now().plusSeconds(300), assessment.end,
                        commitment.requiredArrivalAt(), earlier.get(), true);
                if (earlier.get().arrivalAt().isAfter(commitment.requiredArrivalAt())) {
                    assessment.violation = true;
                    assessment.reasons.add(new Reason("ARRIVAL_DEADLINE_MISSED",
                            "Onward travel at the daily cutoff or closing time misses the required arrival."));
                }
                if (!earlier.get().warnings().isEmpty())
                    assessment.reasons.add(new Reason("RETURN_ROUTE_WARNING", "Review return-route warnings."));
            }
        }
    }

    private static void checkMinimumDuration(Assessment assessment, PlaceCandidate place, Integer minimumMinutes) {
        if (!assessment.end.isAfter(assessment.start))
            return;
        assessment.minutes = Duration.between(assessment.start, assessment.end).toMinutes();
        Duration required = requiredVisit(place, minimumMinutes);
        if (assessment.plan.timingVerified() && Duration.between(assessment.start, assessment.end).compareTo(required) < 0) {
            assessment.violation = true;
            assessment.reasons.add(new Reason("MINIMUM_DURATION_NOT_MET",
                    "The available window is shorter than the requested minimum or verified experience duration."));
        }
    }

    private static Duration requiredVisit(PlaceCandidate place, Integer minimumMinutes) {
        Duration required = Duration.ofMinutes(minimumMinutes == null ? 0 : minimumMinutes);
        if (place.verifiedDuration() != null && place.durationSource() != null
                && place.verifiedDuration().compareTo(required) > 0)
            required = place.verifiedDuration();
        return required;
    }

    public OpenEndedAssessment assessOpenEnded(PlaceCandidate place, LocationObservation location, boolean fresh,
            TravelMode mode, Integer minimumMinutes, Instant departure, Instant requestDeadline) {
        return assessOpenEnded(place, location, fresh, mode, minimumMinutes, departure, requestDeadline, null);
    }

    /** A place that opens later in the window fits from its opening time; the walk time is reused. */
    public OpenEndedAssessment assessOpenEnded(PlaceCandidate place, LocationObservation location, boolean fresh,
            TravelMode mode, Integer minimumMinutes, Instant departure, Instant requestDeadline, Instant windowEnd) {
        if (place.interests().isEmpty())
            return new OpenEndedAssessment(place, OpenEndedAssessment.Suitability.UNAVAILABLE, null, "NOT_ASSESSED",
                    List.of(new Reason("ACTIVITY_RELEVANCE_UNVERIFIED",
                            "Provider categories do not establish an activity worth exploring; no route was requested.")),
                    "No verified activity relevance.", ExplanationKind.SCHEDULE_FACTS);
        var state = new OpenEndedState();
        if (!fresh)
            state.reasons.add(
                    new Reason("LOCATION_STALE_OR_IMPRECISE", "Refresh or reconfirm the starting location before relying on the route."));
        try {
            requireBudget(requestDeadline);
            state.outbound = routes.route(location.coordinates(), place.coordinates(), mode, departure, null).orElse(null);
            if (state.outbound == null)
                state.reasons.add(new Reason("OUTBOUND_ROUTE_UNKNOWN",
                        "No route was returned in the requested mode. No mode was substituted."));
            else {
                if (!state.outbound.warnings().isEmpty())
                    state.reasons.add(new Reason("ROUTE_WARNING", "Review the route provider warnings."));
                checkHoursAtArrival(state, place, minimumMinutes, windowEnd);
            }
        } catch (ProviderUnavailableException failure) {
            state.reasons.add(new Reason("ROUTING_PROVIDER_UNAVAILABLE", failure.getMessage()));
        }
        addLateNightReasons(state, place);
        if (place.admissionRequiresVerification())
            state.reasons.add(new Reason("ADMISSION_UNVERIFIED", "Published hours do not establish entry or ticket availability."));
        return new OpenEndedAssessment(place,
                state.unavailable ? OpenEndedAssessment.Suitability.UNAVAILABLE
                        : state.reasons.stream().allMatch(r -> r.code().equals("OPENS_LATER")) ? OpenEndedAssessment.Suitability.SUITABLE
                            : OpenEndedAssessment.Suitability.VERIFY_DETAILS,
                state.outbound, state.hours, List.copyOf(state.reasons),
                ActivityRelevance.evidence(place),
                ExplanationKind.ACTIVITY_SENTENCE);
    }

    private static final class OpenEndedState {
        final List<Reason> reasons = new ArrayList<>();
        RouteEstimate outbound;
        String hours = "UNKNOWN";
        boolean unavailable;
    }

    private static void checkHoursAtArrival(OpenEndedState state, PlaceCandidate place, Integer minimumMinutes, Instant windowEnd) {
        Instant arrival = state.outbound.arrivalAt();
        if (place.hours() == null) {
            // A walkable area, route or street has no opening hours to check.
            if (AreaTypes.hasNoHoursOrTicket(place))
                state.hours = "NOT_APPLICABLE";
            else state.reasons.add(new Reason("OPENING_HOURS_UNKNOWN", "Date-specific opening hours could not be verified."));
        } else if (arrival.isBefore(place.hours().coverageStart()) || !arrival.isBefore(place.hours().coverageEnd())) {
            state.hours = "OUTSIDE_VERIFIED_COVERAGE";
            state.reasons.add(new Reason("OPENING_HOURS_OUTSIDE_COVERAGE", "Published hours do not cover your estimated arrival."));
        } else {
            checkIntervalAtArrival(state, place, arrival, minimumMinutes, windowEnd);
        }
    }

    private static void checkIntervalAtArrival(OpenEndedState state, PlaceCandidate place, Instant arrival, Integer minimumMinutes,
            Instant windowEnd) {
        var interval = place.hours().intervals().stream()
                .filter(i -> !arrival.isBefore(i.opensAt()) && arrival.isBefore(i.closesAt())).findFirst().orElse(null);
        Instant opens = interval != null ? null : opensLaterAt(place, arrival, minimumMinutes, windowEnd);
        String later = opens == null ? null : localTime(place, opens);
        if (later != null) {
            state.hours = "OPENS_LATER";
            state.reasons.add(new Reason("OPENS_LATER", "Opens at " + later));
        } else if (interval == null) {
            state.hours = "CLOSED_AT_ARRIVAL";
            state.unavailable = true;
            state.reasons.add(new Reason("CLOSED_AT_ARRIVAL",
                    "Published hours show the place closed at estimated arrival. Try another departure; no waiting or visit "
                            + "duration was invented."));
        } else {
            state.hours = "PUBLISHED_OPEN_AT_ARRIVAL";
            Duration required = requiredVisit(place, minimumMinutes);
            if (arrival.plus(required).isAfter(interval.closesAt())) {
                state.unavailable = true;
                state.reasons.add(new Reason("MINIMUM_DURATION_NOT_MET",
                        "Published closing time prevents the requested minimum or verified experience duration at this "
                                + "departure."));
            }
        }
    }

    private static void addLateNightReasons(OpenEndedState state, PlaceCandidate place) {
        boolean lateNight = false;
        if (state.outbound != null && place.timeZone() != null) {
            try {
                int hour = state.outbound.arrivalAt().atZone(ZoneId.of(place.timeZone())).getHour();
                lateNight = hour >= 22 || hour < 6;
            } catch (DateTimeException invalidZone) {
                /* Missing time-of-day evidence remains unknown. */ }
        }
        if (lateNight && !state.hours.equals("PUBLISHED_OPEN_AT_ARRIVAL") && !state.hours.equals("OPENS_LATER") && !state.unavailable
            && !skipsLateNightCheck(place, state.hours))
            state.reasons.add(new Reason("LATE_NIGHT_OPENING_UNVERIFIED",
                    "Estimated arrival is late at night in the provider's destination timezone. Do not treat this as a current option "
                            + "until actual opening/access is verified."));
        if (lateNight && state.hours.equals("PUBLISHED_OPEN_AT_ARRIVAL") && place.interests().contains(ExplorePreference.OUTDOORS))
            state.reasons.add(new Reason("NIGHTTIME_ACCESS_UNVERIFIED",
                    "Published opening hours cover nighttime arrival, but they do not verify lighting or current access conditions."));
    }

    private static Instant opensLaterAt(PlaceCandidate place, Instant arrival, Integer minimumMinutes, Instant windowEnd) {
        if (windowEnd == null || place.timeZone() == null || place.hours() == null) return null;
        final Duration visit = requiredVisit(place, minimumMinutes);
        return place.hours().intervals().stream().filter(i -> i.opensAt().isAfter(arrival) && i.opensAt().isBefore(windowEnd))
                .filter(i -> !i.opensAt().plus(visit).isAfter(i.closesAt()) && !i.opensAt().plus(visit).isAfter(windowEnd))
                .map(PlaceCandidate.OpeningInterval::opensAt).min(Comparator.naturalOrder()).orElse(null);
    }

    private static String localTime(PlaceCandidate place, Instant moment) {
        try {
            return DateTimeFormatter.ofPattern("HH:mm").format(moment.atZone(ZoneId.of(place.timeZone())));
        } catch (DateTimeException invalidZone) {
            return null;
        }
    }

    // An open-air place with no hours skips the daytime check but is still warned about at night.
    private static boolean skipsLateNightCheck(PlaceCandidate place, String hours) {
        return hours.equals("NOT_APPLICABLE") && !AreaTypes.isNaturalPlace(place);
    }

    public Optional<RouteEstimate> directRoute(Coordinates origin,
            Coordinates destination, TravelMode mode, Instant departure) {
        return routes.route(origin, destination, mode, departure, null);
    }

    public VisitFeasibility assessWithoutNextCommitment(PlaceCandidate place, LocationObservation location, boolean fresh, TravelMode mode,
            Integer minimumMinutes, Instant departure, Instant windowEnd, Instant requestDeadline) {
        var outbound = assessOpenEnded(place, location, fresh, mode, minimumMinutes, departure, requestDeadline, windowEnd);
        var reasons = new ArrayList<>(outbound.reasons());
        Instant start = outbound.outbound() == null ? null : outbound.outbound().arrivalAt();
        if (start != null && outbound.openingHoursEvidence().equals("OPENS_LATER")) {
            Instant opens = opensLaterAt(place, start, minimumMinutes, windowEnd);
            if (opens != null) start = opens;
        }
        Instant end = windowEnd;
        boolean impossible = outbound.suitability() == OpenEndedAssessment.Suitability.UNAVAILABLE;
        if (start != null) {
            if (!start.isBefore(windowEnd)) {
                impossible = true;
                reasons.add(new Reason("WINDOW_END_MISSED", "Travel reaches the destination after the selected window ends."));
            }
            if (place.hours() != null) {
                final Instant arrival = start;
                var interval = place.hours().intervals().stream()
                        .filter(i -> !arrival.isBefore(i.opensAt()) && arrival.isBefore(i.closesAt())).findFirst().orElse(null);
                if (interval != null && interval.closesAt().isBefore(end))
                    end = interval.closesAt();
            }
            Duration required = requiredVisit(place, minimumMinutes);
            if (start.plus(required).isAfter(end)) {
                impossible = true;
                reasons.add(new Reason("MINIMUM_DURATION_NOT_MET",
                        "Travel and the requested or verified visit duration exceed the selected window."));
            }
        }
        Long minutes = start == null ? null : Math.max(0, Duration.between(start, end).toMinutes());
        Status status = impossible ? Status.INFEASIBLE : fits(reasons, place) ? Status.FEASIBLE : Status.CONDITIONAL;
        reasons.add(new Reason("NO_ONWARD_COMMITMENT",
                "This finite window has no next commitment; no onward journey or arrival deadline was invented."));
        return new VisitFeasibility(place, status, start, start == null ? null : end, minutes, outbound.outbound(), null,
                List.copyOf(reasons), outbound.explanation(), outbound.explanationKind());
    }

    private static final Set<String> INFORMATION_ONLY = Set.of("ADMISSION_UNVERIFIED", "NO_ONWARD_COMMITMENT", "OPENS_LATER");

    static boolean onlyInformation(List<Reason> reasons) {
        return reasons.stream().allMatch(reason -> INFORMATION_ONLY.contains(reason.code()));
    }

    static final Set<String> OPEN_TO_VISIT_TYPES = Set.of("historical_landmark", "historical_place", "monument", "sculpture", "plaza",
            "fountain");

    /** Landmarks and squares fit without listed hours; the card keeps its "hours not listed" tag. */
    static boolean fits(List<Reason> reasons, PlaceCandidate place) {
        if (onlyInformation(reasons)) return true;
        if (place == null || !OPEN_TO_VISIT_TYPES.contains(place.primaryType())) return false;
        var uncertain = reasons.stream().map(Reason::code).filter(code -> !INFORMATION_ONLY.contains(code)).distinct().toList();
        return uncertain.equals(List.of("OPENING_HOURS_UNKNOWN"))
            && reasons.stream().noneMatch(r -> r.code().equals("ADMISSION_UNVERIFIED"));
    }

    /** True when routes are missing only because the routing provider was down. */
    static boolean routingUnavailable(String contextStatus, List<OpenEndedAssessment> openEnded, List<VisitFeasibility> candidates) {
        return "DESTINATION_LOOKUP_UNAVAILABLE".equals(contextStatus)
                || openEnded.stream().anyMatch(c -> hasRoutingFailure(c.reasons()))
                || candidates.stream().anyMatch(c -> hasRoutingFailure(c.reasons()));
    }

    private static boolean hasRoutingFailure(List<Reason> reasons) {
        return reasons.stream().anyMatch(reason -> reason.code().equals("ROUTING_PROVIDER_UNAVAILABLE"));
    }

    private void requireBudget(Instant deadline) {
        if (Instant.now().isAfter(deadline))
            throw new ProviderUnavailableException("EXPLORE request time budget reached");
    }
}
