package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.Trip;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/**
 * Checks, before anything is saved, that every booking being confirmed falls inside the trip's dates.
 * The itinerary refuses items outside the trip, so without this check the traveller would only learn about it
 * halfway through saving, with no explanation. Dates in the past are fine; only the trip's own dates matter.
 */
public final class TripDateCoverage {
    /** The error code the screen uses to decide whether to offer an "Extend trip" button. */
    public static final String CODE = "TRIP_DATES_DO_NOT_COVER_BOOKINGS";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM uuuu", Locale.ENGLISH);

    /** One booking being confirmed: its name and the local date it starts on. */
    public record Booking(String name, LocalDate date) {}

    private TripDateCoverage() {}

    /** Formats a date the way travellers read it, for example "Tue 27 Oct 2026". */
    public static String readable(LocalDate date) {
        return DAY.format(date);
    }

    /** Does nothing when all bookings fit in the trip; otherwise refuses with a message listing each booking that does not. */
    public static void require(Trip trip, List<Booking> bookings) {
        var outside = new ArrayList<Booking>();
        for (var booking : bookings)
            if (booking.date().isBefore(trip.getStartDate()) || booking.date().isAfter(trip.getEndDate()))
                outside.add(booking);
        if (outside.isEmpty())
            return;
        var needed = needed(trip, bookings);
        var details = new LinkedHashMap<String, Object>();
        details.put("tripStart", trip.getStartDate().toString());
        details.put("tripEnd", trip.getEndDate().toString());
        details.put("requiredStart", needed[0].toString());
        details.put("requiredEnd", needed[1].toString());
        details.put("outsideBookings", outside.stream()
                .map(b -> java.util.Map.of("name", label(b.name()), "date", b.date().toString())).toList());
        throw new TourCorrectionException(HttpStatus.UNPROCESSABLE_ENTITY, CODE, message(trip, outside, needed), details);
    }

    /** The earliest and latest dates the trip must cover to hold its current days and every selected booking. */
    public static LocalDate[] needed(Trip trip, List<Booking> bookings) {
        var first = trip.getStartDate();
        var last = trip.getEndDate();
        for (var booking : bookings) {
            if (booking.date().isBefore(first))
                first = booking.date();
            if (booking.date().isAfter(last))
                last = booking.date();
        }
        return new LocalDate[] {first, last};
    }

    private static String message(Trip trip, List<Booking> outside, LocalDate[] needed) {
        var listed = outside.stream().map(b -> label(b.name()) + " on " + readable(b.date()))
                .collect(java.util.stream.Collectors.joining("; "));
        return "These bookings are outside your trip dates (" + readable(trip.getStartDate()) + " – "
                + readable(trip.getEndDate()) + "): " + listed + ". Extend your trip to " + readable(needed[0]) + " – "
                + readable(needed[1]) + ", confirm only the bookings that fit, or upload this document to the right trip.";
    }

    private static String label(String name) {
        return name == null || name.isBlank() ? "A booking" : name;
    }
}
