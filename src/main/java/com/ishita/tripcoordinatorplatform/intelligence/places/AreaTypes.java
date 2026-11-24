package com.ishita.tripcoordinatorplatform.intelligence.places;

import java.util.List;
import java.util.Set;

/** Areas have no ticket, hours or reviews, so they must not be judged by those rules. Cities and regions are too big to walk. */
public final class AreaTypes {
    private AreaTypes() {}

    private static final Set<String> AREA_TYPES = Set.of("neighborhood", "sublocality", "sublocality_level_1", "sublocality_level_2",
            "sublocality_level_3", "sublocality_level_4", "sublocality_level_5", "colloquial_area");

    public static boolean isAreaType(String type) {
        return type != null && AREA_TYPES.contains(type);
    }

    /** A business that merely carries an area type among other tags is not an area. */
    public static boolean isArea(String primaryType, List<String> types) {
        if (primaryType != null && !primaryType.isBlank()) return isAreaType(primaryType);
        return types != null && types.stream().anyMatch(AreaTypes::isAreaType);
    }

    public static boolean isArea(PlaceCandidate place) {
        return isArea(place.primaryType(), place.types());
    }

    private static final Set<String> ROUTE_TYPES = Set.of("route", "hiking_area");
    private static final Set<String> LANDMARK_PRIMARY = Set.of("historical_landmark", "tourist_attraction", "cultural_landmark");

    /** A business that merely carries a route tag among other tags is not a route. */
    public static boolean isRouteOrStreet(String primaryType, List<String> types) {
        if (types == null && (primaryType == null || primaryType.isBlank())) return false;
        if (primaryType != null && ROUTE_TYPES.contains(primaryType)) return true;
        boolean landmarkOrUnknown = primaryType == null || primaryType.isBlank() || LANDMARK_PRIMARY.contains(primaryType);
        return landmarkOrUnknown && types != null && types.stream().anyMatch(ROUTE_TYPES::contains);
    }

    public static boolean isRouteOrStreet(PlaceCandidate place) {
        return isRouteOrStreet(place.primaryType(), place.types());
    }

    /**
     * Open-air places with no ticket: Google's natural features, plus parks, gardens and plazas. Like a natural feature, one of these has
     * no hours to check when Google gives none. Landmarks and buildings are not included.
     */
    private static final Set<String> NATURAL_TYPES = Set.of("beach", "island", "lake", "river", "mountain_peak", "woods",
            "nature_preserve", "scenic_spot", "park", "city_park", "garden", "botanical_garden", "national_park", "state_park",
            "picnic_ground", "plaza");

    public static boolean isNaturalPlace(String primaryType, List<String> types) {
        if (primaryType != null && !primaryType.isBlank()) return NATURAL_TYPES.contains(primaryType);
        return types != null && types.stream().anyMatch(NATURAL_TYPES::contains);
    }

    public static boolean isNaturalPlace(PlaceCandidate place) {
        return isNaturalPlace(place.primaryType(), place.types());
    }

    /**
     * True when the place has no opening hours or entry ticket to check: a walkable area, a route or street, or a natural place for
     * which Google gave no opening hours. If Google did give hours for a natural place, they are checked like any other place's.
     */
    public static boolean hasNoHoursOrTicket(PlaceCandidate place) {
        return isArea(place) || isRouteOrStreet(place) || (isNaturalPlace(place) && place.hours() == null);
    }
}
