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

    /** Preferences with nothing filled in. */
    public static TravellerPreferences empty() {
        return new TravellerPreferences(null, null, null, null, null, null, null, null, null);
    }

    /** Puts this trip's choices on top of the person's defaults, field by field: a filled-in trip field wins. */
    public TravellerPreferences withOverride(TravellerPreferences trip) {
        return new TravellerPreferences(
                pick(trip.interests, interests), pick(trip.cuisines, cuisines),
                pick(trip.diet, diet), pick(trip.pace, pace), pick(trip.budget, budget),
                pick(trip.maxWalkingMinutes, maxWalkingMinutes), pick(trip.travelModes, travelModes),
                pick(trip.avoid, avoid), pick(trip.travellingWith, travellingWith));
    }

    private static <T> T pick(T tripValue, T personalValue) {
        return tripValue != null ? tripValue : personalValue;
    }
}
