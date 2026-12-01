package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.ReservationStatus;
import com.ishita.tripcoordinatorplatform.model.ReservationType;
import com.ishita.tripcoordinatorplatform.model.TravelDocumentProcessingStatus;
import com.ishita.tripcoordinatorplatform.model.TripStatus;
import com.ishita.tripcoordinatorplatform.notification.ReminderCandidates.BookingToRemind;
import com.ishita.tripcoordinatorplatform.notification.ReminderCandidates.FlightToRemind;
import com.ishita.tripcoordinatorplatform.notification.ReminderCandidates.TripBooking;
import com.ishita.tripcoordinatorplatform.notification.ReminderCandidates.TripToRemind;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

// Dedupe keys make a repeated sweep harmless.
@Component
public class TimeBasedReminders {
    private static final Logger log = LoggerFactory.getLogger(TimeBasedReminders.class);
    private static final DateTimeFormatter TIME_OF_DAY = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    private static final Duration COMING_UP_AHEAD = Duration.ofMinutes(90);
    private static final Duration FLIGHT_TODAY_AHEAD = Duration.ofHours(3);
    private static final Window FLIGHT_TOMORROW = Window.hours(19, 22);
    private static final Window HOTEL_CHECK_IN = Window.hours(9, 12);
    private static final Window TRIP_STARTS = Window.hours(19, 22);
    private static final LocalTime CHECK_OUT_FROM = LocalTime.of(8, 0);
    private static final LocalTime CHECK_OUT_DEFAULT_UNTIL = LocalTime.of(12, 0);
    /** No two zones are more than 14 hours apart from UTC. */
    private static final Duration ZONE_MARGIN = Duration.ofHours(14);
    /** Hotels have no arrive-by time, so this moment is chosen to match nothing. */
    private static final Instant NO_ARRIVE_BY_SEARCH = Instant.parse("9999-12-31T00:00:00Z");

    private record Window(LocalTime from, LocalTime until) {
        static Window hours(int from, int until) {
            return new Window(LocalTime.of(from, 0), LocalTime.of(until, 0));
        }
    }

    /** Every wall-clock day that could be "today" somewhere on Earth. */
    private record Days(LocalDate first, LocalDate last) {
        static Days around(Instant now) {
            return new Days(wallClock(now.minus(ZONE_MARGIN)).toLocalDate(), wallClock(now.plus(ZONE_MARGIN)).toLocalDate());
        }

        LocalDateTime start() {
            return first.atStartOfDay();
        }

        LocalDateTime end() {
            return last.plusDays(1).atStartOfDay();
        }
    }

    private final ReminderCandidates candidates;
    private final NotificationService notifications;

    public TimeBasedReminders(ReminderCandidates candidates, NotificationService notifications) {
        this.candidates = candidates;
        this.notifications = notifications;
    }

    public int sweep(Instant now) {
        return bookingsComingUp(now) + flights(now) + hotelCheckIns(now) + hotelCheckOuts(now) + tripsStartingTomorrow(now);
    }

    private int bookingsComingUp(Instant now) {
        Instant until = now.plus(COMING_UP_AHEAD);
        var found = candidates.bookings(List.of(ReservationType.ACTIVITY, ReservationType.RESTAURANT, ReservationType.TRAIN),
                ReservationStatus.CANCELLED, now, until, wallClock(now.minus(ZONE_MARGIN)), wallClock(until.plus(ZONE_MARGIN)));
        return eachSafely(found, booking -> comingUp(booking, now, until));
    }

    /** Within 90 minutes of the arrive-by time, or of the start when there is no arrive-by time. */
    private int comingUp(BookingToRemind booking, Instant now, Instant until) {
        Optional<ZoneId> zone = zoneOf(booking.timeZone());
        if (zone.isEmpty()) return 0;
        boolean arriveBy = booking.requiredArrival() != null;
        Optional<Instant> target = arriveBy ? Optional.of(booking.requiredArrival()) : momentOf(booking.start(), zone.get());
        if (target.isEmpty() || !target.get().isAfter(now) || target.get().isAfter(until)) return 0;
        String time = TIME_OF_DAY.format(target.get().atZone(zone.get()));
        String place = booking.place() == null || booking.place().isBlank() ? null : booking.place();
        String key = "coming-up:" + booking.reservationId() + ":" + target.get().getEpochSecond();
        return tellTrip(booking.tripId(), "BOOKING_COMING_UP", comingUpTitle(booking, arriveBy, time, place),
                comingUpBody(booking, arriveBy, place), key, true);
    }

    private static String comingUpTitle(BookingToRemind booking, boolean arriveBy, String time, String place) {
        if (!arriveBy) return booking.name() + " starts at " + time;
        return "Arrive by " + time + (place == null ? ": " + booking.name() : " at " + place);
    }

    private static String comingUpBody(BookingToRemind booking, boolean arriveBy, String place) {
        if (arriveBy && place != null) return booking.name();
        return orEmpty(place);
    }

    private int flights(Instant now) {
        var found = candidates.flights(ReservationStatus.CANCELLED, wallClock(now.minus(ZONE_MARGIN)),
                wallClock(now.plus(Duration.ofHours(36)).plus(ZONE_MARGIN)));
        return eachSafely(found, flight -> flight(flight, now));
    }

    /** "Flight today" within 3 hours of departure; "flight tomorrow" from 19:00 to 22:00 the evening before. */
    private int flight(FlightToRemind flight, Instant now) {
        Optional<ZoneId> zone = zoneOf(flight.timeZone());
        if (zone.isEmpty()) return 0;
        Optional<Instant> leaves = momentOf(flight.departure(), zone.get());
        if (leaves.isEmpty() || !leaves.get().isAfter(now)) return 0;
        String time = TIME_OF_DAY.format(leaves.get().atZone(zone.get()));
        String what = flight.flightNumber() + " from " + flight.airportCode() + " at " + time;
        String stamp = flight.segmentId() + ":" + leaves.get().getEpochSecond();
        if (!now.isBefore(leaves.get().minus(FLIGHT_TODAY_AHEAD)))
            return tellTrip(flight.tripId(), "FLIGHT_TODAY", "Flight today: " + what, "Leaves in about 3 hours",
                    "flight-today:" + stamp, true);
        LocalDate dayBefore = leaves.get().atZone(zone.get()).toLocalDate().minusDays(1);
        if (isWithin(now, dayBefore, FLIGHT_TOMORROW, zone.get()))
            return tellTrip(flight.tripId(), "FLIGHT_TOMORROW", "Flight tomorrow: " + what, "",
                    "flight-tomorrow:" + stamp, false);
        return 0;
    }

    private int hotelCheckIns(Instant now) {
        var days = Days.around(now);
        var found = candidates.bookings(List.of(ReservationType.HOTEL), ReservationStatus.CANCELLED,
                NO_ARRIVE_BY_SEARCH, NO_ARRIVE_BY_SEARCH, days.start(), days.end());
        return eachSafely(found, hotel -> hotelCheckIn(hotel, now));
    }

    /** A hotel's check-in time of day may be missing, so only the day matters: 09:00 to 12:00 on that day. */
    private int hotelCheckIn(BookingToRemind hotel, Instant now) {
        Optional<ZoneId> zone = zoneOf(hotel.timeZone());
        if (zone.isEmpty()) return 0;
        LocalDate day = hotel.start().toLocalDate();
        if (!isWithin(now, day, HOTEL_CHECK_IN, zone.get())) return 0;
        return tellTrip(hotel.tripId(), "HOTEL_CHECK_IN", "Check-in today: " + hotel.name(), orEmpty(hotel.place()),
                "hotel-check-in:" + hotel.reservationId() + ":" + day, false);
    }

    private int hotelCheckOuts(Instant now) {
        var days = Days.around(now);
        return eachSafely(candidates.hotelsEnding(ReservationStatus.CANCELLED, days.start(), days.end()),
                hotel -> hotelCheckOut(hotel, now));
    }

    /** From 08:00 on the check-out day until the check-out time; a time of exactly midnight means "day only" (until 12:00). */
    private int hotelCheckOut(TripBooking hotel, Instant now) {
        Optional<ZoneId> zone = zoneOf(hotel.timeZone());
        if (zone.isEmpty()) return 0;
        LocalDate day = hotel.end().toLocalDate();
        boolean timeKnown = !hotel.end().toLocalTime().equals(LocalTime.MIDNIGHT);
        var window = new Window(CHECK_OUT_FROM, timeKnown ? hotel.end().toLocalTime() : CHECK_OUT_DEFAULT_UNTIL);
        if (!isWithin(now, day, window, zone.get())) return 0;
        String title = timeKnown ? "Check out by " + TIME_OF_DAY.format(hotel.end()) + ": " + hotel.name()
                : "Check-out today: " + hotel.name();
        return tellTrip(hotel.tripId(), "HOTEL_CHECK_OUT", title, orEmpty(hotel.place()),
                "hotel-check-out:" + hotel.reservationId() + ":" + day, false);
    }

    private int tripsStartingTomorrow(Instant now) {
        var days = Days.around(now);
        var found = candidates.tripsStarting(TripStatus.CANCELLED, days.first().plusDays(1), days.last().plusDays(1));
        return eachSafely(found, trip -> tripStartsTomorrow(trip, now));
    }

    /**
     * One summary the evening before the trip's first day, in the zone of its first booking. With no booking, no confirmed
     * zone, or a first booking that has already begun, nothing is sent.
     */
    private int tripStartsTomorrow(TripToRemind trip, Instant now) {
        var bookings = candidates.bookingsOfTrip(trip.tripId(), ReservationStatus.CANCELLED);
        if (bookings.isEmpty()) return 0;
        var first = bookings.get(0);
        Optional<ZoneId> zone = zoneOf(first.timeZone());
        if (zone.isEmpty()) return 0;
        Optional<Instant> firstStarts = momentOf(first.start(), zone.get());
        if (firstStarts.isEmpty() || !firstStarts.get().isAfter(now)) return 0;
        if (!isWithin(now, trip.firstDay().minusDays(1), TRIP_STARTS, zone.get())) return 0;
        return tellTrip(trip.tripId(), "TRIP_STARTS_TOMORROW", trip.name() + " starts tomorrow",
                summary(trip, first, bookings), "trip-starts:" + trip.tripId() + ":" + trip.firstDay(), false);
    }

    /** "First up: ..." and, only when there is something, "Still to do: ...". */
    private String summary(TripToRemind trip, TripBooking first, List<TripBooking> bookings) {
        boolean hasTime = !first.start().toLocalTime().equals(LocalTime.MIDNIGHT);
        String firstUp = "First up: " + first.name() + (hasTime ? " at " + TIME_OF_DAY.format(first.start()) : "") + ".";
        List<String> todo = unfinished(trip, bookings);
        return todo.isEmpty() ? firstUp : firstUp + " Still to do: " + String.join(", ", todo) + ".";
    }

    private List<String> unfinished(TripToRemind trip, List<TripBooking> bookings) {
        var todo = new ArrayList<String>();
        long documents = candidates.documentsWithStatus(trip.tripId(), TravelDocumentProcessingStatus.REVIEW_REQUIRED);
        if (documents > 0) todo.add(count(documents, "document") + " to review");
        long nights = nightsWithoutHotel(trip, bookings);
        if (nights > 0) todo.add(count(nights, "night") + " without a hotel");
        long noZone = bookings.stream().filter(booking -> zoneOf(booking.timeZone()).isEmpty()).count();
        if (noZone > 0) todo.add((noZone == 1 ? "1 booking needs" : noZone + " bookings need") + " a time zone");
        return todo;
    }

    private static String count(long number, String thing) {
        return number + " " + thing + (number == 1 ? "" : "s");
    }

    /** Nights from the first day up to (not including) the last day that no hotel stay covers; 0 when the last day is unknown. */
    private static long nightsWithoutHotel(TripToRemind trip, List<TripBooking> bookings) {
        if (trip.lastDay() == null) return 0;
        var hotels = bookings.stream().filter(booking -> booking.type() == ReservationType.HOTEL).toList();
        return trip.firstDay().datesUntil(trip.lastDay()).limit(366)
                .filter(night -> hotels.stream().noneMatch(hotel -> staysOn(hotel, night))).count();
    }

    private static boolean staysOn(TripBooking hotel, LocalDate night) {
        LocalDate in = hotel.start().toLocalDate();
        return hotel.end() == null ? night.equals(in) : !night.isBefore(in) && night.isBefore(hotel.end().toLocalDate());
    }

    private int tellTrip(Long tripId, String type, String title, String body, String dedupeKey, boolean urgent) {
        int created = 0;
        for (Long userId : candidates.memberIds(tripId)) {
            var message = new NewNotification(userId, tripId, NotificationKind.INFO, type, title, body,
                    "/trips/" + tripId + "/itinerary", dedupeKey, urgent);
            if (notifications.createIfNotThere(message)) created++;
        }
        return created;
    }

    /** One bad item is logged and skipped so the others still get their reminder. */
    private static <T> int eachSafely(List<T> items, ToIntFunction<T> check) {
        int created = 0;
        for (T item : items) {
            try {
                created += check.applyAsInt(item);
            } catch (RuntimeException problem) {
                log.warn("Reminder check failed for {}", item, problem);
            }
        }
        return created;
    }

    private static String orEmpty(String text) {
        return text == null ? "" : text;
    }

    private static LocalDateTime wallClock(Instant moment) {
        return LocalDateTime.ofInstant(moment, ZoneOffset.UTC);
    }

    private static boolean isWithin(Instant now, LocalDate day, Window window, ZoneId zone) {
        Optional<Instant> start = momentOf(day.atTime(window.from()), zone);
        Optional<Instant> end = momentOf(day.atTime(window.until()), zone);
        return start.isPresent() && end.isPresent() && !now.isBefore(start.get()) && now.isBefore(end.get());
    }

    private static Optional<ZoneId> zoneOf(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        try {
            return Optional.of(ZoneId.of(name));
        } catch (DateTimeException notAZone) {
            return Optional.empty();
        }
    }

    /**
     * Empty when the local time falls in a clock change gap or overlap, where the offset would be a guess.
     */
    private static Optional<Instant> momentOf(LocalDateTime local, ZoneId zone) {
        if (local == null || zone.getRules().getValidOffsets(local).size() != 1) return Optional.empty();
        return Optional.of(local.atZone(zone).toInstant());
    }
}
