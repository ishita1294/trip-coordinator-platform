package com.ishita.tripcoordinatorplatform.intelligence.explore;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Comparator;

/** Visit times sit on 5-minute marks; a plan gives every place its own time or none (a half-timed plan would force a guess). */
final class VisitTimes {
    private static final long FIVE_MINUTES = 300;

    private VisitTimes() {}

    static boolean onFiveMinuteMark(Instant moment) {
        return moment.getNano() == 0 && moment.getEpochSecond() % FIVE_MINUTES == 0;
    }

    /** Rounded up so a rounded end is never earlier than the real end. */
    static Instant roundUpToFiveMinutes(Instant moment) {
        var wholeSecond = moment.getNano() == 0 ? moment : moment.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        long extra = wholeSecond.getEpochSecond() % FIVE_MINUTES;
        return extra == 0 ? wholeSecond : wholeSecond.plusSeconds(FIVE_MINUTES - extra);
    }

    /** Rounded down so a rounded end is never later than the real end. */
    static Instant roundDownToFiveMinutes(Instant moment) {
        long whole = moment.getEpochSecond();
        return Instant.ofEpochSecond(whole - whole % FIVE_MINUTES);
    }

    /** Rounded down so leaving then never arrives later than the real calculation. */
    static Instant roundDownToMinute(Instant moment) {
        return moment.truncatedTo(ChronoUnit.MINUTES);
    }

    static Duration travelTime(Instant departure, Instant arrival) {
        return Duration.between(departure, arrival);
    }

    /** Rounded up so a spoken "14 min" is never shorter than the real trip. */
    static long minutesRoundedUp(Duration travel) {
        return (travel.toSeconds() + 59) / 60;
    }

    static boolean isTimed(List<ExplorePlanService.Stop> stops) {
        return stops != null && !stops.isEmpty() && stops.stream().allMatch(s -> s != null && s.visitAt() != null);
    }

    static void requireValid(List<ExplorePlanService.Stop> stops) {
        if (stops == null)
            return;
        long timed = stops.stream().filter(s -> s != null && s.visitAt() != null).count();
        if (timed != 0 && timed != stops.size())
            throw new IllegalArgumentException("Give every selected activity a visit time, or none of them.");
        if (stops.stream().anyMatch(s -> s != null && s.visitAt() != null && !onFiveMinuteMark(s.visitAt())))
            throw new IllegalArgumentException("Visit times must be on a 5-minute mark, such as 11:05.");
    }

    static List<ExplorePlanService.Stop> inVisitOrder(List<ExplorePlanService.Stop> stops) {
        if (!isTimed(stops))
            return stops;
        return stops.stream().sorted(Comparator.comparing(ExplorePlanService.Stop::visitAt)).toList();
    }
}
