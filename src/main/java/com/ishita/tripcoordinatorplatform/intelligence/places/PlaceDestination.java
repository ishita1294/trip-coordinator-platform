package com.ishita.tripcoordinatorplatform.intelligence.places;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import java.util.List;

/** Request-scoped provider facts; nothing is guessed when Google names no city, country or neighbourhood; never persisted. */
public record PlaceDestination(String id, String name, String address, Coordinates coordinates,
        String timeZone, String mapsUri, List<PlaceCandidate.Attribution> attributions, String city, String country,
        String neighbourhood) {

    /** True only when Google returned the place that was asked for, with coordinates to route to. */
    public static boolean isVerified(PlaceDestination place, String requestedId) {
        return place != null && requestedId.equals(place.id()) && place.coordinates() != null;
    }
}
