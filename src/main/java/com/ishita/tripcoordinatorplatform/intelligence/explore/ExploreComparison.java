package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Response projections only: no routing, scheduling decisions or AI-parsed numbers. */
public final class ExploreComparison {
    private ExploreComparison() {}

    public record Facts(String placeId, VisitFeasibility.Status status, Long outboundTravelSeconds,
                        Long onwardTravelSeconds, Long totalTravelSeconds, Long availableVisitMinutes,
                        Instant departureAt, Instant latestDepartureAt, Instant requiredArrivalAt, boolean onwardTimingVerified,
                        String openingHoursConfidence, List<VisitFeasibility.Reason> reasons) {}

    public static Facts withStart(Facts facts, ExplorationStartPlanner.Plan start) {
        Long total = facts.totalTravelSeconds();
        if (total != null && start.repositioning() != null) {
            var move = start.repositioning();
            total += Duration.between(move.departureAt(), move.arrivalAt()).toSeconds();
        }
        return new Facts(facts.placeId(), facts.status(), facts.outboundTravelSeconds(), facts.onwardTravelSeconds(), total,
                facts.availableVisitMinutes(), facts.departureAt(), facts.latestDepartureAt(), facts.requiredArrivalAt(),
                facts.onwardTimingVerified(), facts.openingHoursConfidence(), facts.reasons());
    }

    /** All numeric changes are second minus first; unknown inputs produce null, never zero. */
    public record Difference(Long outboundTravelSecondsChange, Long onwardTravelSecondsChange,
                             Long totalTravelSecondsChange, Long visitingMinutesChange,
                             Long departureSecondsChange, Long latestDepartureSecondsChange, Long requiredArrivalSecondsChange,
                             VisitFeasibility.Status firstStatus, VisitFeasibility.Status secondStatus,
                             List<VisitFeasibility.Reason> newUncertainty, List<VisitFeasibility.Reason> resolvedUncertainty,
                             List<VisitFeasibility.Reason> notRecheckedUncertainty) {}
    public static Facts facts(VisitFeasibility value) {
        Long outbound = seconds(value.outbound());
        var plan = value.returnPlan();
        boolean earlierReturnUnknown = hasReason(value, "EARLIER_RETURN_UNVERIFIED");
        Long onward = plan == null || earlierReturnUnknown ? null : seconds(plan.route());
        Instant latestDeparture = plan == null ? null : plan.latestDepartureAt();
        if (latestDeparture != null && value.visitEndsAt() != null && value.visitEndsAt().isBefore(latestDeparture))
            latestDeparture = value.visitEndsAt();
        Long total = hasReason(value, "NO_ONWARD_COMMITMENT") ? outbound
                : outbound == null || onward == null ? null : outbound + onward;
        return new Facts(value.place().id(), value.status(), outbound, onward, total, value.availableVisitMinutes(),
                value.outbound() == null ? null : value.outbound().departureAt(),
                latestDeparture, plan == null ? null : plan.requiredArrivalAt(),
                plan != null && plan.timingVerified() && !earlierReturnUnknown, openingHoursConfidence(value), value.reasons());
    }

    private static boolean hasReason(VisitFeasibility value, String code) {
        return value.reasons().stream().anyMatch(reason -> reason.code().equals(code));
    }

    private static String openingHoursConfidence(VisitFeasibility value) {
        if (hasReason(value, "CLOSED_DURING_WINDOW")) return "CLOSED_DURING_WINDOW";
        if (hasReason(value, "OPENING_HOURS_OUTSIDE_COVERAGE")) return "OUTSIDE_VERIFIED_COVERAGE";
        if (opensAroundVisit(value)) return "PUBLISHED_OPEN_INTERVAL";
        return value.place().hours() == null ? "UNKNOWN" : "NOT_ASSESSED_FOR_WINDOW";
    }

    private static boolean opensAroundVisit(VisitFeasibility value) {
        var starts = value.visitStartsAt();
        var ends = value.visitEndsAt();
        return value.place().hours() != null && starts != null && ends != null && ends.isAfter(starts)
                && value.place().hours().intervals().stream()
                        .anyMatch(interval -> !starts.isBefore(interval.opensAt()) && !ends.isAfter(interval.closesAt()));
    }

    public static Facts facts(VisitFeasibility value, Instant requestedDeparture, Instant requiredArrival) {
        var facts = facts(value);
        return new Facts(facts.placeId(), facts.status(), facts.outboundTravelSeconds(), facts.onwardTravelSeconds(),
                facts.totalTravelSeconds(), facts.availableVisitMinutes(), requestedDeparture, facts.latestDepartureAt(),
                requiredArrival, facts.onwardTimingVerified(), facts.openingHoursConfidence(), facts.reasons());
    }

    public static Facts facts(OpenEndedAssessment value, Instant requestedDeparture) {
        Long outbound = seconds(value.outbound());
        return new Facts(value.place().id(), null, outbound, null, outbound, null, requestedDeparture, null, null, false,
                value.openingHoursEvidence(), value.reasons());
    }

    public static Difference difference(Facts first, Facts second) {
        Set<String> firstCodes = codes(first);
        Set<String> secondCodes = codes(second);
        return new Difference(change(first.outboundTravelSeconds(), second.outboundTravelSeconds()),
                change(first.onwardTravelSeconds(), second.onwardTravelSeconds()),
                change(first.totalTravelSeconds(), second.totalTravelSeconds()),
                change(first.availableVisitMinutes(), second.availableVisitMinutes()),
                instantChange(first.departureAt(), second.departureAt()),
                instantChange(first.latestDepartureAt(), second.latestDepartureAt()),
                instantChange(first.requiredArrivalAt(), second.requiredArrivalAt()), first.status(), second.status(),
                second.reasons().stream().filter(r -> !firstCodes.contains(r.code())).toList(),
                first.reasons().stream().filter(r -> !secondCodes.contains(r.code()) && resolved(r.code(), second)).toList(),
                first.reasons().stream().filter(r -> !secondCodes.contains(r.code()) && !resolved(r.code(), second)).toList());
    }

    // A skipped downstream assessment is not proof that its previous uncertainty is resolved.
    private static boolean resolved(String code, Facts second) {
        boolean windowKnown = second.availableVisitMinutes() != null && second.onwardTimingVerified();
        return switch (code) {
            case "OPENING_HOURS_UNKNOWN", "OPENING_HOURS_OUTSIDE_COVERAGE", "OPEN_WINDOW_UNVERIFIED", "CLOSED_DURING_WINDOW" ->
                    second.openingHoursConfidence().equals("PUBLISHED_OPEN_AT_ARRIVAL")
                    || second.openingHoursConfidence().equals("PUBLISHED_OPEN_INTERVAL")
                    || second.openingHoursConfidence().equals("CLOSED_DURING_WINDOW");
            case "OUTBOUND_ROUTE_UNKNOWN", "ROUTE_WARNING" -> second.outboundTravelSeconds() != null;
            case "RETURN_ROUTE_UNKNOWN", "RETURN_TIMING_UNVERIFIED", "EARLIER_RETURN_UNVERIFIED", "RETURN_ROUTE_WARNING",
                    "COMMITMENT_DESTINATION_UNKNOWN" -> second.onwardTravelSeconds() != null && second.onwardTimingVerified();
            case "ROUTING_PROVIDER_UNAVAILABLE" -> second.outboundTravelSeconds() != null && (second.status() == null
                    || second.onwardTimingVerified());
            case "ARRIVAL_DEADLINE_MISSED", "NO_VISITING_WINDOW", "MINIMUM_DURATION_NOT_MET" -> windowKnown;
            case "LOCATION_STALE_OR_IMPRECISE" -> true; // Assessed independently of routing in every scenario.
            case "ADMISSION_UNVERIFIED" -> false; // Google cannot establish admission availability.
            default -> second.status() == VisitFeasibility.Status.FEASIBLE;
        };
    }
    public static String tradeOff(String firstName, String secondName, Difference difference) {
        if (difference.firstStatus() == null && difference.secondStatus() == null)
            return outboundOnlyTradeOff(firstName, secondName, difference);
        if (difference.visitingMinutesChange() == null || difference.totalTravelSecondsChange() == null)
            return "Missing travel or visiting evidence prevents a complete numerical comparison.";
        String visiting = moreOrLess(difference.visitingMinutesChange(), "the same");
        String travel = moreOrLess(difference.totalTravelSecondsChange(), "the same");
        return secondName + " has " + visiting + " estimated visiting time and " + travel + " total travel than " + firstName
                + " in this scenario. Feasibility and verification requirements still apply.";
    }

    private static String outboundOnlyTradeOff(String firstName, String secondName, Difference difference) {
        Long change = difference.outboundTravelSecondsChange();
        if (change == null) return "Outbound travel difference cannot be verified.";
        return secondName + " has " + Math.abs(change) / 60 + " minutes " + moreOrLess(change, "difference in")
                + " estimated outbound travel than " + firstName + ". No schedule fit or available visiting window was assessed.";
    }

    private static String moreOrLess(long change, String whenZero) {
        return change > 0 ? "more" : change < 0 ? "less" : whenZero;
    }

    public static String tradeOff(String firstName, String secondName, Difference difference,
                                  Facts first, Facts second, TravelMode mode) {
        String advice = shorterJourneyAdvice(firstName, secondName, difference, first, second, mode);
        if (advice == null) advice = lessTravelAdvice(firstName, secondName, difference, first, second);
        return advice != null ? advice : tradeOff(firstName, secondName, difference);
    }

    private static String shorterJourneyAdvice(String firstName, String secondName, Difference difference,
                                               Facts first, Facts second, TravelMode mode) {
        Long change = difference.outboundTravelSecondsChange();
        if (first.status() != null || second.status() != null || change == null || Math.abs(change) < 60) return null;
        boolean firstShorter = change > 0;
        Facts shorter = firstShorter ? first : second;
        Set<String> blockers = Set.of("MINIMUM_DURATION_NOT_MET", "ROUTE_WARNING", "OUTBOUND_ROUTE_UNKNOWN",
                "ROUTING_PROVIDER_UNAVAILABLE");
        if (shorter.openingHoursConfidence().equals("CLOSED_AT_ARRIVAL")
                || shorter.reasons().stream().anyMatch(r -> blockers.contains(r.code()))) return null;
        String travel = mode == TravelMode.WALK ? "walk" : "journey";
        boolean clearToGo = shorter.reasons().isEmpty() && shorter.openingHoursConfidence().equals("PUBLISHED_OPEN_AT_ARRIVAL");
        // This is advice for an explicit convenience priority, not an overall quality winner.
        return "For a shorter " + travel + ", choose " + (firstShorter ? firstName : secondName) + ": about "
                + Math.abs(change) / 60 + " minutes less travel. "
                + (clearToGo ? "Your preference for the other experience may outweigh convenience."
                        : "Check its hours and access first; your preference for the other experience may outweigh convenience.");
    }

    private static String lessTravelAdvice(String firstName, String secondName, Difference difference, Facts first, Facts second) {
        Long travel = difference.totalTravelSecondsChange();
        Long visiting = difference.visitingMinutesChange();
        boolean bothFeasible = first.status() == VisitFeasibility.Status.FEASIBLE
                && second.status() == VisitFeasibility.Status.FEASIBLE;
        if (!bothFeasible || !first.onwardTimingVerified() || !second.onwardTimingVerified() || travel == null || visiting == null)
            return null;
        boolean firstBetter = travel > 0 && visiting >= 0;
        boolean secondBetter = travel < 0 && visiting <= 0;
        if (!firstBetter && !secondBetter) return null;
        return "For less travel, choose " + (firstBetter ? firstName : secondName) + ": about " + Math.abs(travel) / 60
                + " minutes less travel, with no less visiting time. Your interest in the other destination may outweigh "
                + "convenience.";
    }

    private static Set<String> codes(Facts facts) {
        return facts.reasons().stream().map(VisitFeasibility.Reason::code).collect(Collectors.toSet());
    }

    private static Long instantChange(Instant first, Instant second) {
        return first == null || second == null ? null : Duration.between(first, second).getSeconds();
    }

    private static Long change(Long first, Long second) {
        return first == null || second == null ? null : second - first;
    }

    private static Long seconds(RouteEstimate route) {
        if (route == null || route.departureAt() == null || route.arrivalAt() == null
                || route.arrivalAt().isBefore(route.departureAt())) return null;
        return Duration.between(route.departureAt(), route.arrivalAt()).getSeconds();
    }
}
