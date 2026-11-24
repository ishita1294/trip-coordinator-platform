package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The AI maps cuisines to types; anything outside our food list is dropped, so the app never turns a cuisine word into a type itself. */
public record CuisineTypes(Map<String, Set<String>> byCuisine) {
    static final int LONGEST_CUISINE = 30;

    public static final CuisineTypes NONE = new CuisineTypes(Map.of());

    public static CuisineTypes of(Map<String, List<String>> returned) {
        Set<String> allowed = SearchPurpose.FOOD_OR_DRINK.allowedTypes();
        Map<String, Set<String>> kept = new LinkedHashMap<>();
        for (var entry : returned == null ? Map.<String, List<String>>of().entrySet() : returned.entrySet()) {
            String cuisine = entry.getKey() == null ? "" : entry.getKey().strip();
            if (cuisine.isEmpty() || cuisine.length() > LONGEST_CUISINE) continue;
            Set<String> types = new LinkedHashSet<>();
            for (String type : entry.getValue() == null ? List.<String>of() : entry.getValue()) {
                if (type != null && allowed.contains(type)) types.add(type);
            }
            if (!types.isEmpty()) kept.put(cuisine, Set.copyOf(types));
        }
        return new CuisineTypes(Map.copyOf(kept));
    }

    public Set<String> typesOf(String cuisine) {
        return cuisine == null ? Set.of() : byCuisine.getOrDefault(cuisine.strip(), Set.of());
    }

    public boolean fits(String cuisine, List<String> placeTypes) {
        return placeTypes != null && typesOf(cuisine).stream().anyMatch(placeTypes::contains);
    }
}
