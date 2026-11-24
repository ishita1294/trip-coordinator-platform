package com.ishita.tripcoordinatorplatform.intelligence.places;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import java.util.List;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreIntent;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import java.util.Set;

public interface PlacesProvider {
    record DestinationQuery(String name, String address, String locality, Coordinates coordinates) {}
    List<PlaceDestination> findDestinations(DestinationQuery query);
    PlaceDestination destination(String placeId);
    default PlaceCandidate candidate(String placeId) { throw new ProviderUnavailableException("Candidate details are unavailable"); }
    List<PlaceCandidate> nearby(Coordinates origin, ExplorePreference preference, int radiusMeters, int limit);
    default List<PlaceCandidate> nearbyOfTypes(Coordinates origin, ExplorePreference category, List<String> types, int radiusMeters,
            int limit) {
        return nearby(origin, category, radiusMeters, limit);
    }
    default List<PlaceCandidate> nearby(Coordinates origin, ExplorePreference preference, ExploreIntent intent, int radiusMeters,
            int limit) {
        return nearby(origin, preference, radiusMeters, limit);
    }
    default List<PlaceCandidate> searchText(Coordinates origin, String query, int radiusMeters, int limit) {
        throw new ProviderUnavailableException("Text search is unavailable.");
    }
    /** The type is only a hint: results of other types may come back, so callers must check results by what the search was for. */
    default List<PlaceCandidate> searchText(Coordinates origin, String query, int radiusMeters, int limit, String placeType) {
        return searchText(origin, query, radiusMeters, limit);
    }
    default String placeName(String placeId) {
        throw new ProviderUnavailableException("Place names are unavailable.");
    }
    default List<PlaceCandidate> nearbyAdditionalActivities(Coordinates origin, int radiusMeters, int limit,
            Set<ExplorePreference> represented) {
        return List.of();
    }
}
