package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A ranking hint only: it moves places up, never removes them. Scores differ by 1-2 points, so one interest (1.5) is about one step. */
public final class PreferenceScore {
    static final double PER_INTEREST = 1.5;
    static final double PER_CUISINE = 1.0;
    static final double DIET_FIT = 1.0;
    static final double FAMILY_FRIENDLY = 1.0;
    /** Worth two matching interests: the traveller wrote that they want this. */
    public static final double FOUND_BY_NOTES = 3.0;
    static final int ENOUGH_REVIEWS = 50;
    static final double GOOD_RATING = 3.5;
    private static final Set<String> FAMILY_KINDS = Set.of("amusement_park", "zoo", "aquarium", "park", "playground");

    private PreferenceScore() {}

    public static double of(PlaceCandidate place, TravellerPreferences preferences, CuisineTypes cuisineTypes) {
        double score = quality(place);
        score += PER_INTEREST * InterestSearchMap.interestsFitting(preferences.interests(), place).size();
        score += PER_CUISINE * matchingCuisines(place, preferences.cuisines(), cuisineTypes);
        if (DietRules.favours(preferences.diet(), place)) score += DIET_FIT;
        if ("kids".equals(preferences.travellingWith()) && isFamilyFriendly(place)) score += FAMILY_FRIENDLY;
        return score;
    }

    public static double notesSearchBoost(RecommendationContext context, PlaceCandidate place) {
        return context.foundByNotesSearch(place.id()) == null ? 0 : FOUND_BY_NOTES;
    }

    private static double quality(PlaceCandidate place) {
        if (place.rating() == null || place.reviewCount() == null || place.reviewCount() < ENOUGH_REVIEWS) return 0;
        return Math.max(0, place.rating() - GOOD_RATING);
    }

    private static long matchingCuisines(PlaceCandidate place, List<String> cuisines, CuisineTypes cuisineTypes) {
        return (cuisines == null ? List.<String>of() : cuisines).stream()
                .filter(cuisine -> cuisineTypes.fits(cuisine, place.types())).count();
    }

    private static boolean isFamilyFriendly(PlaceCandidate place) {
        return place.types() != null && place.types().stream().anyMatch(FAMILY_KINDS::contains);
    }
}
