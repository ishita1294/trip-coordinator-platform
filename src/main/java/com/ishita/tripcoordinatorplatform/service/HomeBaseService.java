package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tells Explore where to start from when the traveller has no booking to start at: that night's hotel if there is one,
 * otherwise the trip destination whose dates include the day. It only reads saved data and never calls Google.
 */
@Service
public class HomeBaseService {

    /** Where to start from. kind is HOTEL, DESTINATION or NONE; coordinates are only known for hotels that saved them. */
    public record HomeBase(String kind, String name, String address, BigDecimal latitude, BigDecimal longitude,
                           Long bookingId, Long destinationId) {}

    private static final HomeBase NONE = new HomeBase("NONE", null, null, null, null, null, null);

    private final ReservationRepository reservations;
    private final DestinationRepository destinations;

    public HomeBaseService(ReservationRepository reservations, DestinationRepository destinations) {
        this.reservations = reservations;
        this.destinations = destinations;
    }

    /** The starting point for this day of the trip; the caller has already checked trip access. */
    @Transactional(readOnly = true)
    public HomeBase forDay(Long tripId, LocalDate day) {
        var hotel = NightlyHomeBase.hotelForNight(day, reservations.findByTrip_Id(tripId));
        if (hotel.isPresent()) {
            var place = hotel.get().getStructuredLocation();
            return new HomeBase("HOTEL", hotel.get().getName(), place == null ? null : place.getAddress(),
                    place == null ? null : place.getLatitude(), place == null ? null : place.getLongitude(),
                    hotel.get().getId(), null);
        }
        return destinationOn(destinations.findByTrip_Id(tripId), day);
    }

    /** The destination whose arrival-to-departure dates include the day, or NONE. */
    private HomeBase destinationOn(List<Destination> all, LocalDate day) {
        for (var destination : all) {
            var leaves = destination.getDepartureDate() == null ? destination.getArrivalDate() : destination.getDepartureDate();
            if (!day.isBefore(destination.getArrivalDate()) && !day.isAfter(leaves))
                return new HomeBase("DESTINATION", destination.getName() + ", " + destination.getCountry(), null, null, null,
                        null, destination.getId());
        }
        return NONE;
    }
}
