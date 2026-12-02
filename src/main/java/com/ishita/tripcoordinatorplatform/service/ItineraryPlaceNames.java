package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Looks up, live, the Google names of the Explore stops on a trip. Nothing is stored or cached. */
@Service
public class ItineraryPlaceNames {
    public static final String ATTRIBUTION = "Google Maps";

    public record Names(Map<Long, String> names, String attribution) {}

    private final ItineraryItemRepository items;
    private final PlacesProvider places;
    private final GoogleRequestBudget budget;

    public ItineraryPlaceNames(ItineraryItemRepository items, PlacesProvider places, GoogleRequestBudget budget) {
        this.items = items;
        this.places = places;
        this.budget = budget;
    }

    /** Item ID to name, for items that still carry the stop label; an item whose lookup fails is left out. */
    public Names forTrip(Long tripId) {
        Map<String, String> byPlace = new HashMap<>();
        Map<Long, String> names = new LinkedHashMap<>();
        budget.begin("place-names");
        try {
            for (var item : items.findByItinerary_Trip_IdOrderByStartDateTime(tripId)) {
                String placeId = stopPlaceId(item);
                if (placeId == null) continue;
                if (!byPlace.containsKey(placeId)) byPlace.put(placeId, lookUp(placeId));
                String name = byPlace.get(placeId);
                if (name != null) names.put(item.getId(), name);
            }
        } finally {
            budget.end();
        }
        return new Names(names, ATTRIBUTION);
    }

    private static String stopPlaceId(ItineraryItem item) {
        var activity = item.getActivity();
        if (activity == null || !ExplorePlanService.STOP_LABEL.equals(item.getTitle())) return null;
        return activity.getGooglePlaceId();
    }

    private String lookUp(String placeId) {
        try {
            String name = places.placeName(placeId);
            return name == null || name.isBlank() ? null : name;
        } catch (ProviderUnavailableException unavailable) {
            return null;
        }
    }
}
