package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Collections;

/** Only types from our own lists are kept, so the AI can never make us filter on an unknown type. */
public record AvoidedTypes(Set<String> types, boolean partlyUnmatched) {
    public static final AvoidedTypes NONE = new AvoidedTypes(Set.of(), false);

    public static AvoidedTypes of(List<String> returned, boolean partlyUnmatched) {
        Set<String> known = SearchPurpose.knownPlaceTypes();
        Set<String> kept = new LinkedHashSet<>();
        for (String type : returned == null ? List.<String>of() : returned) {
            if (type != null && known.contains(type)) kept.add(type);
        }
        // A type we dropped was not understood either, so the traveller is told part of the text was not used.
        boolean droppedSome = returned != null && kept.size() < returned.stream().distinct().count();
        return new AvoidedTypes(Set.copyOf(kept), partlyUnmatched || droppedSome);
    }

    public boolean matches(String placeType) {
        return placeType != null && types.contains(placeType);
    }

    /** Only the main type counts; an avoided type as a secondary tag does not. */
    public boolean matches(PlaceCandidate place) {
        return matches(place.primaryType());
    }

    public List<String> plainWords() {
        List<String> words = new ArrayList<>(types.stream().map(type -> type.replace('_', ' ')).toList());
        Collections.sort(words);
        return words;
    }
}
