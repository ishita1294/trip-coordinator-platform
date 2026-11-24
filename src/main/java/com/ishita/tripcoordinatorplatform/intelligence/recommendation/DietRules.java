package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Vegetarian or vegan: places Google says do not serve vegetarian food, or meat-focused kinds, are removed unless Google says they do. */
public final class DietRules {
    private static final Set<String> MEAT_OR_FISH_SPECIALISTS = Set.of("steak_house", "barbecue_restaurant", "seafood_restaurant",
            "chicken_restaurant", "chicken_wings_restaurant");
    private static final Set<String> FOOD_KINDS = foodKinds();

    private static Set<String> foodKinds() {
        Set<String> kinds = new HashSet<>(Set.of("restaurant", "cafe", "coffee_shop", "bakery", "food_court", "meal_takeaway",
                "dessert_shop", "ice_cream_shop"));
        PlaceTypeGroups.PURPOSE_FOOD_OR_DRINK.stream().filter(type -> !PlaceTypeGroups.DRINKS_ONLY.contains(type)).forEach(kinds::add);
        return Set.copyOf(kinds);
    }

    private static boolean drinksOnly(PlaceCandidate place) {
        return place.primaryType() != null && PlaceTypeGroups.DRINKS_ONLY.contains(place.primaryType());
    }

    private static boolean drinkFocused(PlaceCandidate place) {
        return place.primaryType() != null && PlaceTypeGroups.DRINK_FOCUSED.contains(place.primaryType());
    }

    private DietRules() {}

    private static Set<String> kindsOf(PlaceCandidate place) {
        Set<String> kinds = new HashSet<>(place.types() == null ? List.<String>of() : place.types());
        if (place.primaryType() != null) kinds.add(place.primaryType());
        return kinds;
    }

    private static boolean followsDiet(String diet) {
        return "vegetarian".equals(diet) || "vegan".equals(diet);
    }

    public static boolean isFoodPlace(PlaceCandidate place) {
        return kindsOf(place).stream().anyMatch(kind -> FOOD_KINDS.contains(kind) || kind.endsWith("_restaurant"));
    }

    /** Drinks-only, drink-focused and nightlife places are never removed for the diet. */
    public static boolean removes(String diet, PlaceCandidate place) {
        if (!followsDiet(diet)) return false;
        if (InterestSearchMap.NIGHTLIFE_TYPES.contains(place.primaryType())) return false;
        if (Boolean.FALSE.equals(place.servesVegetarianFood())) return !drinksOnly(place) && !drinkFocused(place);
        boolean meatFocused = kindsOf(place).stream().anyMatch(MEAT_OR_FISH_SPECIALISTS::contains);
        return meatFocused && !Boolean.TRUE.equals(place.servesVegetarianFood());
    }

    public static boolean favours(String diet, PlaceCandidate place) {
        Set<String> kinds = kindsOf(place);
        if ("vegan".equals(diet)) return kinds.contains("vegan_restaurant");
        return "vegetarian".equals(diet) && (kinds.contains("vegetarian_restaurant") || kinds.contains("vegan_restaurant"));
    }

    /** A vegan traveller still gets a note when Google says vegetarian: that says nothing about vegan. */
    public static String noteFor(String diet, PlaceCandidate place) {
        if (!followsDiet(diet) || drinksOnly(place) || !isFoodPlace(place) || favours(diet, place)) return null;
        if ("vegetarian".equals(diet) && Boolean.TRUE.equals(place.servesVegetarianFood())) return null;
        return "Check " + diet + " options";
    }
}
