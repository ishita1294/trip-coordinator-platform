package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.model.Destination;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** A hint only: the traveller clicks it and previews again, and that preview is the real check. */
final class VisitTimeSuggester {
    record Basis(PlaceCandidate place, Destination destination, int visitMinutes, Instant earliestArrival, Instant windowStart,
            Duration travelAfter, Instant mustReachNextBy) {
        Basis withVisitMinutes(int minutes) {
            return new Basis(place, destination, minutes, earliestArrival, windowStart, travelAfter, mustReachNextBy);
        }

        Basis withNothingAfter(Instant windowEnd) {
            return new Basis(place, destination, visitMinutes, earliestArrival, windowStart, Duration.ZERO, windowEnd);
        }
    }

    private VisitTimeSuggester() {}

    static Optional<Instant> suggest(Instant chosen, Basis basis) {
        var lowest = basis.earliestArrival().isAfter(basis.windowStart()) ? basis.earliestArrival() : basis.windowStart();
        return NearestWorkingTime.find(chosen, lowest, basis.mustReachNextBy(), start -> works(start, basis));
    }

    static Optional<Instant> earliestFrom(Instant from, Basis basis) {
        return NearestWorkingTime.find(from, from, basis.mustReachNextBy(), start -> works(start, basis));
    }

    private static boolean works(Instant start, Basis basis) {
        var end = VisitTimes.roundUpToFiveMinutes(start.plusSeconds(basis.visitMinutes() * 60L));
        if (end.plus(basis.travelAfter()).isAfter(basis.mustReachNextBy()))
            return false;
        var zone = basis.place().timeZone();
        return ExplorePlanService.checkVisit(basis.place(), start, end, basis.visitMinutes()).blocker() == null
                && !OrderedVisitPlanner.outsideDestinationDates(basis.destination(), zone, start, end);
    }
}
