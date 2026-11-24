package com.ishita.tripcoordinatorplatform.intelligence.places;

import java.util.*;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;

public final class ActivityRelevance {
    private ActivityRelevance() {}
    private static final Set<String> ROAD = Set.of("intersection", "route", "street_address", "road", "roundabout", "traffic_circle");
    private static final Set<String> ALWAYS_ROAD = Set.of("intersection", "street_address", "road", "roundabout", "traffic_circle");
    private static final Set<String> WORSHIP = PlaceTypeGroups.WORSHIP;
    public static boolean entertainmentVenue(PlaceCandidate place) {
        String primary = Objects.toString(place.primaryType(), "");
        return Set.of("movie_theater", "performing_arts_theater", "bowling_alley", "amusement_center", "amusement_park",
                "video_arcade", "concert_hall", "comedy_club", "aquarium", "zoo").contains(primary)
                || PlaceTypeGroups.PURPOSE_ENTERTAINMENT.contains(primary)
                || (PlaceTypeGroups.PURPOSE_ACTIVITY.contains(primary) && !"spa".equals(primary));
    }
    private static boolean isRoad(PlaceCandidate place, String primary) {
        boolean roadEvidence = ROAD.contains(primary) || place.types().stream().anyMatch(ROAD::contains);
        if (!roadEvidence) return false;
        boolean hardRoad = ALWAYS_ROAD.contains(primary) || place.types().stream().anyMatch(ALWAYS_ROAD::contains);
        // The exception is only for an attraction or landmark that also carries a route type, never for a place whose main type is a road.
        boolean walkableStreet = AreaTypes.isRouteOrStreet(place) && place.searchedForSights() && !ROAD.contains(primary);
        return hardRoad || !walkableStreet;
    }

    /** Only Google place types decide this; the name is never read. */
    public static String notVisitableReason(PlaceCandidate place) {
        String primary = Objects.toString(place.primaryType(), "");
        // A street also listed as an attraction is a stroll, not traffic infrastructure, when a sight or area search found it.
        if (isRoad(place, primary)) return "ROAD_INFRASTRUCTURE_NOT_VISITOR_ACTIVITY";
        return null;
    }

    private static boolean hasVerifiedExperience(PlaceCandidate place) {
        return place.verifiedDuration() != null
                && !place.verifiedDuration().isNegative() && !place.verifiedDuration().isZero()
                && place.durationSource() != null && !place.durationSource().isBlank();
    }

    public static String rejection(PlaceCandidate place) {
        String notVisitable = notVisitableReason(place);
        if (notVisitable != null) return notVisitable;
        String primary = Objects.toString(place.primaryType(), "");
        if (Set.of("plaza", "fountain", "historical_landmark", "cultural_landmark").contains(primary)
                && !hasVerifiedExperience(place) && !place.searchedForSights())
            return "GENERIC_LANDMARK_VISITOR_VALUE_UNVERIFIED";
        if (place.interests().isEmpty()) return "ACTIVITY_RELEVANCE_UNVERIFIED";
        return null;
    }
    public static String family(PlaceCandidate place) {
        if (WORSHIP.contains(Objects.toString(place.primaryType(),""))) return "SPIRITUAL_HERITAGE";
        return place.interests().stream().filter(p -> p != ExplorePreference.RELAXATION)
                .sorted().findFirst().map(Enum::name).orElse("UNVERIFIED");
    }
    public static String evidence(PlaceCandidate place) {
        if (rejection(place) != null) return "Visitor activity evidence is insufficient.";
        return switch (Objects.toString(place.primaryType(), "")) {
            case "movie_theater" -> "A cinema option if you feel like watching a film.";
            case "performing_arts_theater", "concert_hall", "comedy_club" ->
                    "A venue for live entertainment; check what is on before going.";
            case "bowling_alley" -> "An option for a bowling outing.";
            case "video_arcade", "amusement_center", "amusement_park" -> "An option for games or amusement activities.";
            case "shopping_mall" -> "A shopping centre for browsing several shops in one stop.";
            case "clothing_store", "womens_clothing_store", "sportswear_store", "shoe_store" -> "A place to browse fashion or footwear.";
            case "market", "flea_market", "farmers_market" -> "A market option for browsing local stalls and shops.";
            case "electronics_store" -> "A stop for browsing electronics.";
            case "book_store" -> "A place to browse books.";
            default -> switch (family(place)) {
                case "SPIRITUAL_HERITAGE" -> "A place of worship to consider if a spiritual or cultural visit interests you.";
                case "CULTURE" -> "An option for a museum, art or cultural visit.";
                case "FOOD" -> "An option for a meal, coffee or refreshment stop.";
                case "SHOPPING" -> "An option for browsing shops.";
                case "OUTDOORS" -> "An option for spending time outdoors.";
                case "ENTERTAINMENT" -> "An option for a leisure outing.";
                default -> "A sightseeing option to consider if this kind of visit interests you.";
            };
        };
    }
}
