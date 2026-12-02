package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CoreTripOperations;
import com.ishita.tripcoordinatorplatform.service.ItineraryPlaceNames;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class ItineraryPlaceNamesController {
    private final CoreTripOperations authorization;
    private final ItineraryPlaceNames placeNames;

    public ItineraryPlaceNamesController(CoreTripOperations authorization, ItineraryPlaceNames placeNames) {
        this.authorization = authorization;
        this.placeNames = placeNames;
    }

    @GetMapping("/trips/{tripId}/itinerary/place-names")
    public ItineraryPlaceNames.Names placeNames(@PathVariable Long tripId) {
        return authorization.read(tripId, () -> placeNames.forTrip(tripId));
    }
}
