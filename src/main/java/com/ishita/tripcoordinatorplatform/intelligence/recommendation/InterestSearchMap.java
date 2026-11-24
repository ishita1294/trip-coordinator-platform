package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

public final class InterestSearchMap {
    public static final int MAX_SEARCHES = 3;

    // The app's interest checkboxes mapped to Google Table A place types.

    public static final List<String> CULTURE_TYPES = PlaceTypeGroups.MUSEUMS;

    public static final List<String> HISTORY_TYPES = Stream.concat(PlaceTypeGroups.LANDMARKS.stream(),
            PlaceTypeGroups.SIGHTSEEING.stream().sorted()).distinct().toList();

    public static final List<String> FOOD_TYPES = PlaceTypeGroups.FOOD;

    public static final List<String> MARKET_TYPES = List.of("market", "farmers_market", "flea_market");

    public static final List<String> SHOPPING_TYPES = PlaceTypeGroups.SHOPPING;

    public static final List<String> NATURE_TYPES = PlaceTypeGroups.PURPOSE_NATURE;

    public static final List<String> NIGHTLIFE_TYPES = List.of("night_club", "live_music_venue", "comedy_club", "karaoke", "dance_hall",
            "casino", "bar", "pub", "irish_pub", "cocktail_bar", "wine_bar", "lounge_bar", "beer_garden", "brewpub", "sports_bar");

    public static final List<String> RELAXATION_TYPES = List.of("spa", "sauna", "massage", "wellness_center", "garden",
            "botanical_garden");

    private static final Set<String> MARKET_KINDS = Set.of("market", "flea_market", "farmers_market", "food_market");

    private static final Set<String> VIEWPOINT_KINDS = Set.of("scenic_spot", "observation_deck", "lookout", "viewpoint");
    private static final Set<String> HISTORY_LIKE = Set.of("history", "culture", "art");

    private InterestSearchMap() {}

    static boolean isViewpoint(PlaceCandidate place) {
        if (VIEWPOINT_KINDS.contains(place.primaryType())) return true;
        return place.types() != null && place.types().stream().anyMatch(VIEWPOINT_KINDS::contains);
    }

    public static ExplorePreference searchFor(String interest) {
        if (interest == null) return null;
        return switch (interest) {
            case "culture", "art" -> ExplorePreference.CULTURE;
            case "history" -> ExplorePreference.SIGHTSEEING;
            case "food" -> ExplorePreference.FOOD;
            case "markets", "shopping" -> ExplorePreference.SHOPPING;
            case "nature", "outdoors" -> ExplorePreference.OUTDOORS;
            case "relaxation" -> ExplorePreference.RELAXATION;
            case "nightlife" -> ExplorePreference.ENTERTAINMENT;
            default -> null;
        };
    }

    public static List<String> typesFor(String interest) {
        if (interest == null) return List.of();
        return switch (interest) {
            case "culture", "art" -> CULTURE_TYPES;
            case "history" -> HISTORY_TYPES;
            case "food" -> FOOD_TYPES;
            case "markets" -> MARKET_TYPES;
            case "shopping" -> SHOPPING_TYPES;
            case "nature", "outdoors" -> NATURE_TYPES;
            case "nightlife" -> NIGHTLIFE_TYPES;
            case "relaxation" -> RELAXATION_TYPES;
            default -> List.of();
        };
    }

    public static List<ExplorePreference> searchesFor(List<String> interests, int most) {
        Set<ExplorePreference> searches = new LinkedHashSet<>();
        for (String interest : interests == null ? List.<String>of() : interests) {
            ExplorePreference search = searchFor(interest);
            if (search != null && searches.size() < most) searches.add(search);
        }
        return new ArrayList<>(searches);
    }

    /** "Markets" is stricter than "shopping": only a real market counts. */
    public static List<String> interestsFitting(List<String> interests, PlaceCandidate place) {
        List<String> fitting = new ArrayList<>();
        boolean viewpoint = isViewpoint(place);
        for (String interest : interests == null ? List.<String>of() : interests) {
            // A viewpoint is only "sightseeing" to Google, which is not history, culture or art.
            if (viewpoint && HISTORY_LIKE.contains(interest)) continue;
            ExplorePreference search = searchFor(interest);
            boolean kindFits = search != null && place.interests() != null && place.interests().contains(search);
            if (kindFits && (!"markets".equals(interest) || isRealMarket(place))) fitting.add(interest);
        }
        return fitting;
    }

    static boolean isRealMarket(PlaceCandidate place) {
        List<String> kinds = place.types() == null ? List.of() : place.types();
        return kinds.stream().anyMatch(MARKET_KINDS::contains) || MARKET_KINDS.contains(place.primaryType());
    }
}
