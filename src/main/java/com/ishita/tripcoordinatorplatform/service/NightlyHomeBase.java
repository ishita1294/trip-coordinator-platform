package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.model.ReservationType;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Works out where the traveller sleeps each night of a trip. The hotel booked for a night is the "home base" for that
 * night, which Explore can use as a starting point and the trip health check uses to spot nights with no bed.
 * A hotel covers a night when the night is on or after check-in and before check-out.
 */
public final class NightlyHomeBase {

    private NightlyHomeBase() {}

    /** Returns the hotel booked for the night that starts on this date, if there is one. */
    public static Optional<Reservation> hotelForNight(LocalDate night, List<Reservation> reservations) {
        for (var reservation : reservations)
            if (reservation.getType() == ReservationType.HOTEL && coversNight(reservation, night))
                return Optional.of(reservation);
        return Optional.empty();
    }

    /** Lists every night of the trip (the last day has no night) that has no hotel booked. */
    public static List<LocalDate> nightsWithoutAHotel(LocalDate tripStart, LocalDate tripEnd, List<Reservation> reservations) {
        var missing = new ArrayList<LocalDate>();
        for (var night = tripStart; night.isBefore(tripEnd); night = night.plusDays(1))
            if (hotelForNight(night, reservations).isEmpty())
                missing.add(night);
        return missing;
    }

    /** True when the hotel's stay includes the night that starts on this date. */
    private static boolean coversNight(Reservation hotel, LocalDate night) {
        var checkIn = hotel.getStartDateTime().toLocalDate();
        var checkOut = hotel.getEndDateTime() == null ? checkIn.plusDays(1) : hotel.getEndDateTime().toLocalDate();
        return !night.isBefore(checkIn) && night.isBefore(checkOut);
    }
}
