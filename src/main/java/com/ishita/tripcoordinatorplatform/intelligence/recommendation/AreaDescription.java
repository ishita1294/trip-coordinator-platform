package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;

/** City and country only, never a street address; never stored. */
public final class AreaDescription {
    private AreaDescription() {}

    public static String from(String city, String country) {
        String area = Arrays.stream(new String[] {city, country}).filter(Objects::nonNull).map(String::trim)
                .filter(part -> !part.isEmpty()).collect(Collectors.joining(", "));
        return area.isEmpty() ? null : area;
    }
}
