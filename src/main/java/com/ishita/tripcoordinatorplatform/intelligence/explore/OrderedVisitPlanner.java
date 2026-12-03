package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.model.Destination;
import static com.ishita.tripcoordinatorplatform.intelligence.explore.VisitWording.clock;
import static com.ishita.tripcoordinatorplatform.intelligence.explore.VisitWording.legWords;
import static com.ishita.tripcoordinatorplatform.intelligence.explore.VisitWording.travelWords;
import static com.ishita.tripcoordinatorplatform.intelligence.explore.VisitWording.visitWords;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.time.temporal.ChronoUnit;

/** Never changes the places, order or visit lengths to make things fit; it only reports what does not. */
final class OrderedVisitPlanner {
    static boolean outsideDestinationDates(Destination destination, String zone, Instant begins, Instant ends) {
        return begins.atZone(ZoneId.of(zone)).toLocalDate().isBefore(destination.getArrivalDate())
                || destination.getDepartureDate() != null
                        && ends.atZone(ZoneId.of(zone)).toLocalDate().isAfter(destination.getDepartureDate());
    }

    interface Lookups {
        PlaceCandidate place(String placeId);

        Destination destination(Long destinationId);

        String destinationRevision(Destination destination);

        Optional<RouteEstimate> route(Coordinates from, Coordinates to, TravelMode mode, Instant leaveAt);
    }

    record Setup(Coordinates from, TravelMode mode, TravelMode onwardMode, Instant firstLeavesAt, Instant earliestStart,
            Instant deadline, Instant windowEnd, Instant requestedStart, Coordinates nextBooking) {}

    record Result(String blockedReason, List<ExplorePlanService.Visit> visits, List<String> reasons, Instant suggestedStart,
            RouteEstimate onward, Instant finishedAt, List<String> planReasons, List<ExplorePlanService.Clash> clashes) {
        static Result blocked(String reason) {
            return new Result(reason, List.of(), List.of(), null, null, null, List.of(), List.of());
        }
    }

    private static final String ZONE_PROBLEM = "The activity timezone is unknown or differs from the selected trip destination. "
            + "Clarify the destination first.";
    private static final String ROUTE_PROBLEM = "Travel to a selected activity is unavailable or has unresolved warnings.";

    // A visit is never shortened below this many minutes to make it fit.
    private static final int MAX_SHORTENED_TO = 15;

    private record Shorter(int minutes, Instant startsAt) {}

    /** One planned visit with what is needed to suggest times for it. */
    private record Leg(ExplorePlanService.Visit visit, VisitTimeSuggester.Basis basis, boolean onlyLateBecauseOfPrevious) {}

    private final Lookups lookups;

    OrderedVisitPlanner(Lookups lookups) {
        this.lookups = lookups;
    }

    Result plan(List<ExplorePlanService.Stop> stops, Setup setup) {
        var run = new Run(setup);
        for (var stop : VisitTimes.inVisitOrder(stops)) {
            var blocked = run.addVisit(stop);
            if (blocked != null)
                return Result.blocked(blocked);
        }
        run.addOnwardTrip();
        return run.result();
    }

    private final class Run {
        private final Setup setup;
        private final List<Leg> legs = new ArrayList<>();
        private final List<String> reasons = new ArrayList<>();
        private final List<String> planReasons = new ArrayList<>();
        private final List<ExplorePlanService.Clash> clashes = new ArrayList<>();
        private Instant suggested;
        private Coordinates from;
        private Instant at;
        private RouteEstimate onward;
        private final List<String> pending = new ArrayList<>();
        private boolean late;
        private Instant earliestArrival;
        private boolean timed;

        Run(Setup setup) {
            this.setup = setup;
            this.from = setup.from();
            this.at = setup.firstLeavesAt();
        }

        String addVisit(ExplorePlanService.Stop stop) {
            pending.clear();
            late = false;
            timed = stop.visitAt() != null;
            var place = lookups.place(stop.placeId());
            if (place == null || !stop.placeId().equals(place.id()) || place.coordinates() == null || place.name() == null
                    || place.name().isBlank())
                throw new ProviderUnavailableException("A selected activity could not be verified; no alternative was substituted.");
            var destination = lookups.destination(stop.destinationId());
            if (place.timeZone() == null || !ZoneId.getAvailableZoneIds().contains(place.timeZone())
                    || !place.timeZone().equals(destination.getTimezone()))
                return ZONE_PROBLEM;
            var inbound = legTo(stop, place);
            if (inbound.isEmpty())
                return ROUTE_PROBLEM;
            checkAndRecord(stop, place, destination, inbound.get());
            from = place.coordinates();
            at = legs.getLast().visit().endsAt();
            return null;
        }

        private Optional<RouteEstimate> legTo(ExplorePlanService.Stop stop, PlaceCandidate place) {
            var earliest = lookups.route(from, place.coordinates(), setup.mode(), at);
            if (earliest.isEmpty() || !ExplorePlanService.validRoute(earliest.get(), setup.mode(), at))
                return Optional.empty();
            if (stop.visitAt() == null)
                return earliest;
            earliestArrival = earliest.get().arrivalAt();
            if (earliest.get().arrivalAt().isAfter(stop.visitAt())) {
                reasons.add(ExplorePlanService.label(place) + lateProblem(stop, place, earliest.get()));
                pending.add(lateShort(stop, place, earliest.get()));
                late = true;
                return earliest;
            }
            return Optional.of(leaveLater(stop, place, earliest.get()));
        }

        private String lateProblem(ExplorePlanService.Stop stop, PlaceCandidate place, RouteEstimate earliest) {
            if (!legs.isEmpty() && stop.visitAt().isBefore(at))
                return "would start before the previous visit ends.";
            return "cannot be reached by " + clock(stop.visitAt(), place.timeZone()) + ". The earliest you could arrive is "
                    + clock(VisitTimes.roundUpToFiveMinutes(earliest.arrivalAt()), place.timeZone()) + ".";
        }

        private String lateShort(ExplorePlanService.Stop stop, PlaceCandidate place, RouteEstimate earliest) {
            if (legs.isEmpty())
                return "Cannot arrive by " + clock(stop.visitAt(), place.timeZone()) + " - earliest "
                        + clock(VisitTimes.roundUpToFiveMinutes(earliest.arrivalAt()), place.timeZone()) + ".";
            var previous = legs.getLast().visit();
            var trip = legWords(VisitTimes.travelTime(earliest.departureAt(), earliest.arrivalAt()), earliest.mode());
            var earliestStart = clock(VisitTimes.roundUpToFiveMinutes(earliest.arrivalAt()), place.timeZone());
            var endsAt = clock(previous.endsAt(), previous.timeZone());
            if (stop.visitAt().isBefore(at))
                return previous.name() + " runs until " + endsAt + ", and the " + trip + ", so the earliest you can reach " + place.name()
                        + " is " + earliestStart + ".";
            return "Cannot start at " + clock(stop.visitAt(), place.timeZone()) + ": " + previous.name() + " ends at " + endsAt
                    + " and the " + trip + ". Earliest " + earliestStart + ".";
        }

        // Transit is asked again for the later departure because its timetable differs; a late result keeps the earlier trip.
        private RouteEstimate leaveLater(ExplorePlanService.Stop stop, PlaceCandidate place, RouteEstimate earliest) {
            var travel = VisitTimes.travelTime(earliest.departureAt(), earliest.arrivalAt());
            var latestLeave = VisitTimes.roundDownToMinute(stop.visitAt().minus(travel));
            if (!latestLeave.isAfter(earliest.departureAt()))
                return earliest;
            if (setup.mode() != TravelMode.TRANSIT)
                return new RouteEstimate(earliest.mode(), latestLeave, latestLeave.plus(travel), earliest.distanceMeters(),
                        earliest.warnings(), earliest.attributions());
            var later = lookups.route(from, place.coordinates(), setup.mode(), latestLeave);
            boolean usable = later.isPresent() && ExplorePlanService.validRoute(later.get(), setup.mode(), latestLeave)
                    && !later.get().arrivalAt().isAfter(stop.visitAt());
            return usable ? later.get() : earliest;
        }

        private void checkAndRecord(ExplorePlanService.Stop stop, PlaceCandidate place, Destination destination,
                RouteEstimate inbound) {
            boolean timed = stop.visitAt() != null;
            Instant begins = timed ? stop.visitAt() : inbound.arrivalAt();
            Instant ends = begins.plusSeconds(stop.visitMinutes() * 60L);
            if (timed)
                ends = VisitTimes.roundUpToFiveMinutes(ends);
            var check = ExplorePlanService.checkVisit(place, begins, ends, stop.visitMinutes());
            if (check.blocker() != null) {
                reasons.add(ExplorePlanService.label(place) + check.blocker());
                pending.add(hoursProblem(check, begins, place));
            }
            boolean fits = !begins.isBefore(setup.earliestStart()) && !ends.isAfter(setup.deadline());
            if (!fits) {
                reasons.add(ExplorePlanService.label(place) + "does not fit in your free time.");
                pending.add("Does not fit in your free time.");
            }
            if (check.blocker() != null && check.opensAt() != null && fits && legs.isEmpty() && !timed)
                suggested = ExplorePlanService.suggestion(setup.requestedStart(), check.opensAt(), begins, ends, setup.deadline(),
                        setup.windowEnd());
            ExplorePlanService.requireLocalInterval(begins, ends, place.timeZone());
            if (outsideDestinationDates(destination, place.timeZone(), begins, ends)) {
                reasons.add(ExplorePlanService.label(place) + "is outside the dates of the destination you chose.");
                pending.add("Outside the dates of the destination you chose.");
            }
            var visit = new ExplorePlanService.Visit(place.id(), stop.destinationId(), place.name(), place.timeZone(), begins, ends,
                    stop.visitMinutes(), inbound, place.attributions(), lookups.destinationRevision(destination), check.warnings(),
                    List.copyOf(pending), null, null, check.usualHours());
            var basis = new VisitTimeSuggester.Basis(place, destination, stop.visitMinutes(), earliestArrival, setup.earliestStart(),
                    Duration.ZERO, setup.deadline());
            // True when its only problem is the visit before it running on (shown as a clash on that one).
            boolean onlyLate = late && pending.size() == 1 && !legs.isEmpty();
            legs.add(new Leg(visit, basis, onlyLate));
        }

        private String hoursProblem(ExplorePlanService.VisitCheck check, Instant begins, PlaceCandidate place) {
            if (check.blockerKind() == ExplorePlanService.BlockerKind.CLOSES_EARLY)
                return "Closes at " + clock(check.closesAt(), place.timeZone()) + ", before the visit ends.";
            if (check.blockerKind() != ExplorePlanService.BlockerKind.CLOSED)
                return "Needs longer than the visit you chose.";
            String closed = "Closed at " + clock(begins, place.timeZone());
            return check.opensAt() == null ? closed + "." : closed + " - opens " + opensWhen(check.opensAt(), begins, place) + ".";
        }

        private String opensWhen(Instant opens, Instant begins, PlaceCandidate place) {
            var zone = ZoneId.of(place.timeZone());
            boolean sameDay = opens.atZone(zone).toLocalDate().equals(begins.atZone(zone).toLocalDate());
            return sameDay ? clock(opens, place.timeZone()) : ExplorePlanService.opensText(opens, place.timeZone());
        }

        private ExplorePlanService.Visit visit(int i) {
            return legs.get(i).visit();
        }

        void addOnwardTrip() {
            if (setup.nextBooking() == null)
                return;
            var leg = lookups.route(from, setup.nextBooking(), setup.onwardMode(), at);
            if (leg.isEmpty() || !ExplorePlanService.validRoute(leg.get(), setup.onwardMode(), at)) {
                reasons.add("The trip to your next booking could not be checked.");
                planReasons.add("The trip to your next booking could not be checked.");
                return;
            }
            onward = leg.get();
            if (onward.arrivalAt().isAfter(setup.deadline())) {
                reasons.add("You would not reach your next booking in time.");
                planReasons.add("You would not reach your next booking in time.");
            }
            at = onward.arrivalAt();
        }

        Result result() {
            var withTimes = withSuggestions();
            return new Result(null, withTimes, List.copyOf(reasons), suggested, onward, at, List.copyOf(planReasons),
                    List.copyOf(clashes));
        }

        private List<ExplorePlanService.Visit> withSuggestions() {
            var result = new ArrayList<ExplorePlanService.Visit>();
            for (int i = 0; i < legs.size(); i++) {
                var visit = visit(i);
                if (!timed || visit.problems().isEmpty()) {
                    result.add(visit);
                    continue;
                }
                var suggestion = knownBasis(i).flatMap(basis -> VisitTimeSuggester.suggest(visit.startsAt(), basis));
                var withTime = visit.withSuggestedAt(suggestion.orElse(null));
                result.add(suggestion.isPresent() ? withTime : explainedByNextVisit(i, withTime));
            }
            moveClashesToThePlan(result);
            return List.copyOf(result);
        }

        // A clash between two places is listed once for the plan, not under each place.
        private void moveClashesToThePlan(List<ExplorePlanService.Visit> result) {
            for (int i = 0; i < result.size(); i++) {
                var visit = result.get(i);
                var before = i == 0 ? null : result.get(i - 1);
                boolean lateOnlyBecauseOfPrevious = i > 0 && legs.get(i).onlyLateBecauseOfPrevious();
                if (visit.conflict() != null && !visit.problems().isEmpty()) {
                    var way = visit.conflict();
                    clashes.add(new ExplorePlanService.Clash(visit.placeId(), visit.name(), visit.startsAt(), way.otherPlaceId(),
                            way.otherName(), way.otherStartsAt(), visit.problems().getFirst(), way.ownStartsAt(), way.moveOtherTo(),
                            way.shorterMinutes(), way.shorterStartsAt()));
                    result.set(i, visit.withoutProblems());
                } else if (lateOnlyBecauseOfPrevious && before.conflict() != null) {
                    result.set(i, visit.withoutProblems());
                } else if (lateOnlyBecauseOfPrevious && visit.problems().size() == 1) {
                    var shorter = shorterFirstVisit(i - 1);
                    clashes.add(new ExplorePlanService.Clash(before.placeId(), before.name(), before.startsAt(), visit.placeId(),
                            visit.name(), visit.startsAt(), visit.problems().getFirst(), null, visit.suggestedAt(),
                            shorter == null ? null : shorter.minutes(), shorter == null ? null : shorter.startsAt()));
                    result.set(i, visit.withoutProblems());
                }
            }
        }

        private Shorter shorterFirstVisit(int i) {
            var known = knownBasis(i);
            return known.isEmpty() ? null : shorterFit(i, known.get(), visit(i).startsAt());
        }

        private Optional<VisitTimeSuggester.Basis> knownBasis(int i) {
            var basis = legs.get(i).basis();
            Duration travelAfter = Duration.ZERO;
            Instant reachBy = setup.deadline();
            if (i + 1 < legs.size()) {
                var next = visit(i + 1);
                travelAfter = VisitTimes.travelTime(next.inbound().departureAt(), next.inbound().arrivalAt());
                reachBy = next.startsAt();
            } else if (setup.nextBooking() != null && onward == null) {
                return Optional.empty();
            } else if (onward != null) {
                travelAfter = VisitTimes.travelTime(onward.departureAt(), onward.arrivalAt());
            }
            return Optional.of(new VisitTimeSuggester.Basis(basis.place(), basis.destination(), basis.visitMinutes(),
                    basis.earliestArrival(), basis.windowStart(), travelAfter, reachBy));
        }

        private ExplorePlanService.Visit explainedByNextVisit(int i, ExplorePlanService.Visit visit) {
            var known = knownBasis(i);
            if (known.isEmpty() || i + 1 >= legs.size())
                return visit;
            var own = VisitTimeSuggester.suggest(visit.startsAt(), known.get().withNothingAfter(setup.deadline()));
            if (own.isEmpty())
                return visit;
            var other = visit(i + 1);
            var conflict = new ExplorePlanService.Conflict(other.placeId(), other.name(), other.startsAt(), own.get(),
                    moveNextTo(i, own.get()).orElse(null), null, null);
            var shorter = shorterFit(i, known.get(), visit.startsAt());
            if (shorter != null)
                conflict = new ExplorePlanService.Conflict(conflict.otherPlaceId(), conflict.otherName(), conflict.otherStartsAt(),
                        conflict.ownStartsAt(), conflict.moveOtherTo(), shorter.minutes(), shorter.startsAt());
            return visit.withConflict(clashSentence(i, other, own.get()), conflict);
        }

        private String clashSentence(int i, ExplorePlanService.Visit other, Instant ownStart) {
            var end = VisitTimes.roundUpToFiveMinutes(ownStart.plusSeconds(legs.get(i).basis().visitMinutes() * 60L));
            var travel = VisitTimes.travelTime(other.inbound().departureAt(), other.inbound().arrivalAt());
            var reach = end.plus(travel);
            reach = reach.truncatedTo(ChronoUnit.MINUTES).equals(reach) ? reach
                    : reach.truncatedTo(ChronoUnit.MINUTES).plusSeconds(60);
            return "Doesn't fit: the earliest you can reach " + visit(i).name() + " is "
                    + clock(ownStart, other.timeZone()) + ". With "
                    + visitWords(legs.get(i).basis().visitMinutes()) + " visit and the " + travelWords(travel, other.inbound().mode())
                    + ", you'd reach " + other.name() + " at " + clock(reach, other.timeZone()) + ", after it starts at "
                    + clock(other.startsAt(), other.timeZone()) + ".";
        }

        private Optional<Instant> moveNextTo(int i, Instant ownStart) {
            var next = visit(i + 1);
            var end = VisitTimes.roundUpToFiveMinutes(ownStart.plusSeconds(legs.get(i).basis().visitMinutes() * 60L));
            var travel = VisitTimes.travelTime(next.inbound().departureAt(), next.inbound().arrivalAt());
            return knownBasis(i + 1).flatMap(basis -> VisitTimeSuggester.earliestFrom(
                    VisitTimes.roundUpToFiveMinutes(end.plus(travel)), basis));
        }

        private Shorter shorterFit(int i, VisitTimeSuggester.Basis known, Instant chosen) {
            for (int minutes = (known.visitMinutes() - 1) / 5 * 5; minutes >= MAX_SHORTENED_TO; minutes -= 5) {
                var start = VisitTimeSuggester.suggest(chosen, known.withVisitMinutes(minutes));
                if (start.isPresent())
                    return new Shorter(minutes, start.get());
            }
            return null;
        }

    }
}
