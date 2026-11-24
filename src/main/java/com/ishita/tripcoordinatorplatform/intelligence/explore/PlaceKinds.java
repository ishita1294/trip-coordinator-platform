package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.InterestSearchMap;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.SearchPurpose;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;

/**
 * The screen shows at most MAX_OF_ONE_KIND of a kind; hidden places must not count towards "enough results". Mirrors frontend
 * spreadByKind.js.
 */
public final class PlaceKinds {
    private PlaceKinds() {}

    /** Keep the same as the screen. */
    static final int MAX_OF_ONE_KIND = 3;

    static final int MAX_OF_A_WISHED_KIND = 5;

    private static final Set<String> GENERAL_KINDS = Set.of("tourist_attraction", "point_of_interest", "establishment");

    public static final String FOOD_AND_DRINK = "food_and_drink";

    public static final String NIGHTLIFE = "nightlife";

    static boolean isNightlife(PlaceCandidate place, Map<String, SearchPurpose> foundFor) {
        return foundFor != null && foundFor.get(place.id()) == SearchPurpose.ENTERTAINMENT
                && InterestSearchMap.NIGHTLIFE_TYPES.contains(place.primaryType());
    }

    public static String kindOf(PlaceCandidate place, Map<String, SearchPurpose> foundFor) {
        if (isNightlife(place, foundFor)) return NIGHTLIFE;
        if (PlaceTypeGroups.isFoodOrDrinkPlace(place)) return FOOD_AND_DRINK;
        String kind = place.primaryType() == null || place.primaryType().isBlank() ? "other" : place.primaryType();
        boolean general = kind.equals("other") || GENERAL_KINDS.contains(kind);
        SearchPurpose purpose = foundFor == null ? null : foundFor.get(place.id());
        return general && purpose != null ? purpose.name().toLowerCase(Locale.ROOT) : kind;
    }

    public static int kindLimit(PlaceCandidate place, Set<SearchPurpose> wishes, Map<String, SearchPurpose> foundFor) {
        if (wishes != null && wishes.contains(SearchPurpose.ENTERTAINMENT) && isNightlife(place, foundFor)) return MAX_OF_A_WISHED_KIND;
        if (wishes == null || wishes.isEmpty() || PlaceTypeGroups.isFoodOrDrinkPlace(place)) return MAX_OF_ONE_KIND;
        boolean wished = wishes.stream().anyMatch(wish -> wish != SearchPurpose.FOOD_OR_DRINK && wish.accepts(place.primaryType()));
        return wished ? MAX_OF_A_WISHED_KIND : MAX_OF_ONE_KIND;
    }

    static int shownCount(List<PlaceCandidate> places, Map<String, SearchPurpose> foundFor, Set<SearchPurpose> wishes) {
        return kindCounts(places, foundFor).entrySet().stream().mapToInt(e -> Math.min(e.getValue(), limitOfKind(places, foundFor, wishes,
            e.getKey())))
                .sum();
    }

    private static int limitOfKind(List<PlaceCandidate> places, Map<String, SearchPurpose> foundFor, Set<SearchPurpose> wishes,
            String kind) {
        return places.stream().filter(p -> kindOf(p, foundFor).equals(kind)).mapToInt(p -> kindLimit(p, wishes, foundFor)).max()
                .orElse(MAX_OF_ONE_KIND);
    }

    static int kindCount(List<PlaceCandidate> places, Map<String, SearchPurpose> foundFor) {
        return kindCounts(places, foundFor).size();
    }

    private static Map<String, Integer> kindCounts(List<PlaceCandidate> places, Map<String, SearchPurpose> foundFor) {
        Map<String, Integer> counts = new HashMap<>();
        places.forEach(place -> counts.merge(kindOf(place, foundFor), 1, Integer::sum));
        return counts;
    }
}
