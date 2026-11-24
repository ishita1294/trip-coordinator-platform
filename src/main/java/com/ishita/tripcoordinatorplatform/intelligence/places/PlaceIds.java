package com.ishita.tripcoordinatorplatform.intelligence.places;

import java.util.regex.Pattern;

/** The shape Google gives place IDs; anything else is refused before it goes into a request. */
public final class PlaceIds {
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9_-]{1,255}");

    private PlaceIds() {}

    public static boolean isValid(String id) {
        return id != null && VALID.matcher(id).matches();
    }
}
