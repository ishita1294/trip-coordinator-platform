package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.model.ReservationStatus;
import com.ishita.tripcoordinatorplatform.model.ReservationType;
import com.ishita.tripcoordinatorplatform.model.TravelDocumentProcessingStatus;
import com.ishita.tripcoordinatorplatform.model.TripStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

// The query window is 14 hours wider than needed because zones differ; TimeBasedReminders does the exact timing.
public interface ReminderCandidates extends Repository<Reservation, Long> {

    // Start is a local wall-clock time; timeZone is null until the booking's zone is confirmed.
    record BookingToRemind(Long reservationId, Long tripId, ReservationType type, String name, String place,
                           LocalDateTime start, Instant requiredArrival, String timeZone) {
    }

    // Departure is a local wall-clock time at the departure airport.
    record FlightToRemind(Long segmentId, Long tripId, String flightNumber, String airportCode, LocalDateTime departure,
                          String timeZone) {
    }

    record TripToRemind(Long tripId, String name, LocalDate firstDay, LocalDate lastDay) {
    }

    // Start and end are local wall-clock times; a flight uses its departure airport's zone.
    record TripBooking(Long reservationId, Long tripId, ReservationType type, String name, String place,
                       LocalDateTime start, LocalDateTime end, String timeZone) {
    }

    /** Bookings of these kinds that are not cancelled, arrive-by within the window, or (with no arrive-by) start within it. */
    @Query("""
            select new com.ishita.tripcoordinatorplatform.notification.ReminderCandidates$BookingToRemind(r.id, r.trip.id, r.type, r.name,
                   r.location, r.startDateTime, r.requiredArrivalAt, r.scheduleTimeZone)
            from Reservation r
            where r.type in :types and (r.status is null or r.status <> :cancelled)
              and ((r.requiredArrivalAt is not null and r.requiredArrivalAt > :now and r.requiredArrivalAt <= :until)
                or (r.requiredArrivalAt is null and r.startDateTime >= :from and r.startDateTime <= :to))
            """)
    List<BookingToRemind> bookings(@Param("types") Collection<ReservationType> types, @Param("cancelled") ReservationStatus cancelled,
                                   @Param("now") Instant now, @Param("until") Instant until,
                                   @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Flight legs of bookings that are not cancelled and leave within the wall-clock window. */
    @Query("""
            select new com.ishita.tripcoordinatorplatform.notification.ReminderCandidates$FlightToRemind(
                   s.id, s.reservation.trip.id, s.flightNumber,
                   s.departureAirportCode, s.departureDateTime, s.departureTimeZone)
            from FlightSegment s
            where s.departureDateTime >= :from and s.departureDateTime <= :to
              and (s.reservation.status is null or s.reservation.status <> :cancelled)
            """)
    List<FlightToRemind> flights(@Param("cancelled") ReservationStatus cancelled, @Param("from") LocalDateTime from,
                                 @Param("to") LocalDateTime to);

    /** Hotels that are not cancelled and whose check-out falls within the wall-clock window. */
    @Query("""
            select new com.ishita.tripcoordinatorplatform.notification.ReminderCandidates$TripBooking(
                   r.id, r.trip.id, r.type, r.name, r.location, r.startDateTime, r.endDateTime, r.scheduleTimeZone)
            from Reservation r
            where r.type = com.ishita.tripcoordinatorplatform.model.ReservationType.HOTEL
              and (r.status is null or r.status <> :cancelled)
              and r.endDateTime >= :from and r.endDateTime <= :to
            """)
    List<TripBooking> hotelsEnding(@Param("cancelled") ReservationStatus cancelled, @Param("from") LocalDateTime from,
                                   @Param("to") LocalDateTime to);

    /** Trips (not cancelled) whose first day is within the range. */
    @Query("""
            select new com.ishita.tripcoordinatorplatform.notification.ReminderCandidates$TripToRemind(
                   t.id, t.name, t.startDate, t.endDate)
            from Trip t
            where t.startDate >= :from and t.startDate <= :to and (t.status is null or t.status <> :cancelled)
            """)
    List<TripToRemind> tripsStarting(@Param("cancelled") TripStatus cancelled, @Param("from") LocalDate from,
                                     @Param("to") LocalDate to);

    /** Every booking of the trip that is not cancelled, earliest first. A flight takes its zone from its first leg. */
    @Query("""
            select new com.ishita.tripcoordinatorplatform.notification.ReminderCandidates$TripBooking(
                   r.id, r.trip.id, r.type, r.name, r.location, r.startDateTime, r.endDateTime,
                   coalesce(r.scheduleTimeZone, (select min(s.departureTimeZone) from FlightSegment s where s.reservation = r)))
            from Reservation r
            where r.trip.id = :tripId and (r.status is null or r.status <> :cancelled)
            order by r.startDateTime
            """)
    List<TripBooking> bookingsOfTrip(@Param("tripId") Long tripId, @Param("cancelled") ReservationStatus cancelled);

    /** How many of the trip's documents have been read and are still waiting for the traveller's review. */
    @Query("select count(d) from TravelDocument d where d.trip.id = :tripId and d.processingStatus = :status")
    long documentsWithStatus(@Param("tripId") Long tripId, @Param("status") TravelDocumentProcessingStatus status);

    /** The ids of everyone who is a member of the trip. */
    @Query("select m.user.id from TripMember m where m.trip.id = :tripId")
    List<Long> memberIds(@Param("tripId") Long tripId);
}
