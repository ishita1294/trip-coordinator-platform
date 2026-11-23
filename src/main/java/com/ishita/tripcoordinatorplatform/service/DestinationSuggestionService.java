package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DestinationSuggestionService {

    private final ReservationRepository reservations;
    private final DestinationRepository destinations;

    public DestinationSuggestionService(ReservationRepository reservations, DestinationRepository destinations) {
        this.reservations = reservations;
        this.destinations = destinations;
    }

    @Transactional(readOnly = true)
    public List<DestinationSuggestions.Suggestion> suggest(Long tripId) {
        return DestinationSuggestions.from(reservations.findByTrip_Id(tripId), destinations.findByTrip_Id(tripId));
    }
}
