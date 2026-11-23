package com.ishita.tripcoordinatorplatform.preferences;

import java.util.List;

/**
 * What one traveller likes. Every field is optional: an empty field means "not said yet".
 * The same shape is used for a person's own defaults and for their changes on one trip;
 * travellingWith only makes sense for a trip, so it is refused on the personal defaults.
 */
public record TravellerPreferences(
        List<String> interests,
        List<String> cuisines,
        String diet,
        String pace,
        String budget,
        Integer maxWalkingMinutes,
        List<String> travelModes,
        List<String> avoid,
        String travellingWith) {

    /** Reads an older budget word (low, medium, high) as its current level so every reader sees only the four current ones. */
    public TravellerPreferences {
        budget = Budgets.current(budget);
    }

    public static TravellerPreferences empty() {
        return new TravellerPreferences(null, null, null, null, null, null, null, null, null);
    }
}
