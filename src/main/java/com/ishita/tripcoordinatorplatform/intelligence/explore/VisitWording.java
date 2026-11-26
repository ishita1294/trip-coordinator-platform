package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** The short phrases used in visit plan messages. */
final class VisitWording {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private VisitWording() {}

    static String clock(Instant moment, String zone) {
        return moment.atZone(ZoneId.of(zone)).format(CLOCK);
    }

    /** For example "walk takes 12 min". */
    static String legWords(Duration travel, TravelMode mode) {
        long minutes = VisitTimes.minutesRoundedUp(travel);
        return kind(mode) + " takes " + (minutes > 60 ? durationWords(minutes) : minutes + " min");
    }

    /** For example "12-minute walk". */
    static String travelWords(Duration travel, TravelMode mode) {
        long minutes = VisitTimes.minutesRoundedUp(travel);
        return (minutes > 60 ? durationWords(minutes) : minutes + "-minute") + " " + kind(mode);
    }

    /** For example "a 45-minute". */
    static String visitWords(int minutes) {
        return "a " + (minutes > 60 ? durationWords(minutes) : minutes + "-minute");
    }

    private static String kind(TravelMode mode) {
        return mode == TravelMode.WALK ? "walk" : mode == TravelMode.DRIVE ? "drive" : "transit trip";
    }

    private static String durationWords(long minutes) {
        long hours = minutes / 60, rest = minutes % 60;
        return rest == 0 ? hours + " h" : hours + " h " + rest + " min";
    }
}
