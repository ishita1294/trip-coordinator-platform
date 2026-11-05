package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.Location;
import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.model.ReservationStatus;
import com.ishita.tripcoordinatorplatform.model.ReservationType;
import com.ishita.tripcoordinatorplatform.model.TravelDocument;
import com.ishita.tripcoordinatorplatform.model.TravelDocumentProcessingStatus;
import com.ishita.tripcoordinatorplatform.model.Trip;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * The trip health checks. Each check looks at the trip's saved data and returns plain-language problems, each with the
 * action that fixes it. Nothing here changes data or calls an outside service, so the report is always worked out fresh.
 */
public final class TripHealthChecks {

    /** One problem found: which check found it, what is wrong in plain words, and what the traveller can do about it. */
    public record Issue(String check, String message, String action, Long bookingId, Long documentId) {}

    private static final Set<ReservationType> NEED_AN_ADDRESS =
            Set.of(ReservationType.HOTEL, ReservationType.RESTAURANT, ReservationType.ACTIVITY);
    private static final double FASTEST_GROUND_KM_PER_HOUR = 130;
    private static final double FASTEST_FLIGHT_KM_PER_HOUR = 800;
    private static final double SAME_PLACE_KM = 5;
    private static final double LONGEST_GROUND_JOURNEY_KM = 500;
    private static final long AIRPORT_MINUTES = 180;

    private TripHealthChecks() {}

    /** Runs every check and returns all the problems found, in a fixed order. */
    public static List<Issue> all(Trip trip, List<Reservation> allBookings, List<TravelDocument> documents) {
        var bookings = allBookings.stream().filter(b -> b.getStatus() != ReservationStatus.CANCELLED).toList();
        var issues = new ArrayList<Issue>();
        issues.addAll(bookingsOutsideTripDates(trip, bookings));
        issues.addAll(impossibleTravel(bookings));
        issues.addAll(nightsWithoutAHotel(trip, bookings));
        issues.addAll(bookingsWithoutAnAddress(bookings));
        issues.addAll(documentsNotConfirmedYet(documents));
        return issues;
    }

    /** Bookings that start before the trip begins or after it ends. */
    static List<Issue> bookingsOutsideTripDates(Trip trip, List<Reservation> bookings) {
        var issues = new ArrayList<Issue>();
        if (trip.getStartDate() == null || trip.getEndDate() == null)
            return issues;
        for (var booking : bookings) {
            var day = booking.getStartDateTime().toLocalDate();
            if (day.isBefore(trip.getStartDate()) || day.isAfter(trip.getEndDate()))
                issues.add(new Issue("BOOKING_OUTSIDE_TRIP_DATES",
                        "\"" + booking.getName() + "\" is on " + TripDateCoverage.readable(day) + ", which is outside your trip dates.",
                        "Change the trip dates to include it, or check the booking's date.", booking.getId(), null));
        }
        return issues;
    }

    /** Neighbouring bookings that are too far apart for the time between them (only when both places and time zones are known). */
    static List<Issue> impossibleTravel(List<Reservation> bookings) {
        var issues = new ArrayList<Issue>();
        var inOrder = bookings.stream().sorted(Comparator.comparing(Reservation::getStartDateTime)).toList();
        for (int i = 0; i + 1 < inOrder.size(); i++) {
            var tooTight = tooTightToTravel(inOrder.get(i), inOrder.get(i + 1));
            if (tooTight != null)
                issues.add(tooTight);
        }
        return issues;
    }

    /** Nights of the trip that have no hotel booked. */
    static List<Issue> nightsWithoutAHotel(Trip trip, List<Reservation> bookings) {
        var issues = new ArrayList<Issue>();
        if (trip.getStartDate() == null || trip.getEndDate() == null)
            return issues;
        for (var night : NightlyHomeBase.nightsWithoutAHotel(trip.getStartDate(), trip.getEndDate(), bookings))
            issues.add(new Issue("NIGHT_WITHOUT_A_HOTEL", "No hotel is booked for the night of " + TripDateCoverage.readable(night) + ".",
                    "Add a hotel booking for that night, or ignore this if you are staying with friends or travelling overnight.",
                    null, null));
        return issues;
    }

    /** Hotels, restaurants and activities that have no address or meeting point saved. */
    static List<Issue> bookingsWithoutAnAddress(List<Reservation> bookings) {
        var issues = new ArrayList<Issue>();
        for (var booking : bookings)
            if (NEED_AN_ADDRESS.contains(booking.getType()) && !hasAPlace(booking.getStructuredLocation()))
                issues.add(new Issue("BOOKING_WITHOUT_AN_ADDRESS",
                        "\"" + booking.getName() + "\" has no address or meeting point.",
                        "Open the booking and add where it is, so travel times and free time can be worked out.", booking.getId(), null));
        return issues;
    }

    /** Uploaded documents whose readings have not been confirmed into bookings yet. */
    static List<Issue> documentsNotConfirmedYet(List<TravelDocument> documents) {
        var issues = new ArrayList<Issue>();
        for (var document : documents)
            if (document.getProcessingStatus() == TravelDocumentProcessingStatus.REVIEW_REQUIRED)
                issues.add(new Issue("DOCUMENT_NOT_CONFIRMED",
                        "\"" + document.getOriginalFileName() + "\" has been read but its bookings are not saved yet.",
                        "Open the document, check what was read and confirm it.", null, document.getId()));
        return issues;
    }

    /** True when the place has an address, a name or coordinates. */
    private static boolean hasAPlace(Location place) {
        if (place == null)
            return false;
        return notBlank(place.getAddress()) || notBlank(place.getName()) || place.getLatitude() != null;
    }

    private static boolean notBlank(String text) {
        return text != null && !text.isBlank();
    }

    /**
     * Returns a problem when going from the first booking to the second cannot be done in the time between them, else null.
     * The times are compared as real moments, each in its own booking's time zone, so a trip across zones is judged fairly.
     * If a place or a time zone is unknown, or a local time does not clearly exist, nothing is guessed and nothing is reported.
     */
    private static Issue tooTightToTravel(Reservation first, Reservation second) {
        var from = whereItEnds(first);
        var to = second.getStructuredLocation();
        var leaves = momentOf(endOf(first), first.getScheduleTimeZone());
        var arrivesBy = momentOf(second.getStartDateTime(), second.getScheduleTimeZone());
        if (!hasCoordinates(from) || !hasCoordinates(to) || leaves == null || arrivesBy == null)
            return null;
        double km = kilometres(from, to);
        if (km < SAME_PLACE_KM)
            return null;
        long minutesAvailable = Duration.between(leaves, arrivesBy).toMinutes();
        long minutesNeeded = fastestPossibleMinutes(km);
        if (minutesNeeded <= minutesAvailable)
            return null;
        return new Issue("IMPOSSIBLE_TRAVEL",
                "There are only " + Math.max(minutesAvailable, 0) + " minutes between \"" + first.getName() + "\" and \""
                        + second.getName() + "\", but they are about " + Math.round(km) + " km apart.",
                "Check the times, or move one of the two bookings.", second.getId(), null);
    }

    /** The least time the journey could take: by road or rail for short distances, by plane plus airport time for long ones. */
    private static long fastestPossibleMinutes(double km) {
        if (km <= LONGEST_GROUND_JOURNEY_KM)
            return Math.round(km / FASTEST_GROUND_KM_PER_HOUR * 60);
        return Math.round(km / FASTEST_FLIGHT_KM_PER_HOUR * 60) + AIRPORT_MINUTES;
    }

    /** Turns a local time and its time zone into a real moment; null if the zone is unknown or the local time is skipped or repeated. */
    private static Instant momentOf(LocalDateTime local, String timeZone) {
        if (timeZone == null)
            return null;
        var zone = ZoneId.of(timeZone);
        if (zone.getRules().getValidOffsets(local).size() != 1)
            return null;
        return local.atZone(zone).toInstant();
    }

    /** Where the booking finishes: its saved ending place if it has one, otherwise its main place. */
    private static Location whereItEnds(Reservation booking) {
        var ending = booking.getEndingLocation();
        return hasCoordinates(ending) ? ending : booking.getStructuredLocation();
    }

    private static LocalDateTime endOf(Reservation booking) {
        return booking.getEndDateTime() == null ? booking.getStartDateTime() : booking.getEndDateTime();
    }

    private static boolean hasCoordinates(Location place) {
        return place != null && place.getLatitude() != null && place.getLongitude() != null;
    }

    /** Straight-line distance between two places in kilometres (haversine formula). */
    private static double kilometres(Location a, Location b) {
        double lat1 = Math.toRadians(a.getLatitude().doubleValue()), lat2 = Math.toRadians(b.getLatitude().doubleValue());
        double dLat = lat2 - lat1, dLon = Math.toRadians(b.getLongitude().doubleValue() - a.getLongitude().doubleValue());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371 * 2 * Math.asin(Math.sqrt(h));
    }
}
