package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
        Map<Long, String> placeByItem = new LinkedHashMap<>();
        for (var item : items.findByItinerary_Trip_IdOrderByStartDateTime(tripId)) {
            String placeId = stopPlaceId(item);
            if (placeId != null) placeByItem.put(item.getId(), placeId);
        }
        Map<String, String> byPlace = namesFor(placeByItem.values());
        Map<Long, String> names = new LinkedHashMap<>();
        placeByItem.forEach((itemId, placeId) -> {
            if (byPlace.containsKey(placeId)) names.put(itemId, byPlace.get(placeId));
        });
        return new Names(names, ATTRIBUTION);
    }

    /** Place ID to name, each place looked up once; a place whose lookup fails is left out. */
    public Map<String, String> namesFor(Collection<String> placeIds) {
        Map<String, String> names = new HashMap<>();
        budget.begin("place-names");
        try {
            for (String placeId : new LinkedHashSet<>(placeIds)) {
                String name = lookUp(placeId);
                if (name != null) names.put(placeId, name);
            }
        } finally {
            budget.end();
        }
        return names;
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
