package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Loads a trip's bookings and destinations and asks {@link DestinationSuggestions} what destinations are missing. */
@Service
public class DestinationSuggestionService {

    private final ReservationRepository reservations;
    private final DestinationRepository destinations;

    public DestinationSuggestionService(ReservationRepository reservations, DestinationRepository destinations) {
        this.reservations = reservations;
        this.destinations = destinations;
    }

    /** Suggestions for one trip, worked out fresh on every request; the caller has already checked trip access. */
    @Transactional(readOnly = true)
    public List<DestinationSuggestions.Suggestion> suggest(Long tripId) {
        return DestinationSuggestions.from(reservations.findByTrip_Id(tripId), destinations.findByTrip_Id(tripId));
    }
}
