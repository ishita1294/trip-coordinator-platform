package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.TreeSet;

/** An AREA accepts no place type; a type in no list is not a trip activity and is dropped. */
public enum SearchPurpose {
    SIGHT(Set.copyOf(PlaceTypeGroups.PURPOSE_SIGHT)),
    AREA(Set.of()),
    NATURE(Set.copyOf(PlaceTypeGroups.PURPOSE_NATURE)),
    ENTERTAINMENT(Set.copyOf(PlaceTypeGroups.PURPOSE_ENTERTAINMENT)),
    ACTIVITY(Set.copyOf(PlaceTypeGroups.PURPOSE_ACTIVITY)),
    FOOD_OR_DRINK(Set.copyOf(PlaceTypeGroups.PURPOSE_FOOD_OR_DRINK)),
    SHOPPING(Set.copyOf(PlaceTypeGroups.PURPOSE_SHOPPING));

    public static final String NO_TYPE = "none";

    private final Set<String> allowedTypes;

    SearchPurpose(Set<String> allowedTypes) {
        this.allowedTypes = allowedTypes;
    }

    public Set<String> allowedTypes() {
        return allowedTypes;
    }

    /** An AREA needs "none"; a NATURE idea may use "none"; every other purpose needs one of its types. */
    public boolean accepts(String placeType) {
        if (NO_TYPE.equals(placeType)) return this == AREA || this == NATURE;
        return this != AREA && placeType != null && allowedTypes.contains(placeType);
    }

    public static Optional<SearchPurpose> parse(String name) {
        return name == null ? Optional.empty() : Arrays.stream(values()).filter(p -> p.name().equals(name)).findFirst();
    }

    public static Set<String> knownPlaceTypes() {
        Set<String> all = new TreeSet<>();
        for (SearchPurpose purpose : values()) all.addAll(purpose.allowedTypes);
        return all;
    }

    public static List<String> allPlaceTypes() {
        List<String> result = new ArrayList<>(knownPlaceTypes());
        result.add(NO_TYPE);
        return result;
    }
}
