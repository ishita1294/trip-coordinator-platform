package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/** One set of preferences that works for everyone in a group. */
public final class GroupPreferences {
    private static final List<String> BUDGETS_LOWEST_FIRST = List.of("budget", "sensible", "upscale", "luxury");

    private GroupPreferences() {}

    /** Empty when there is no way of getting around that everyone accepts. */
    public static Set<TravelMode> sharedModes(List<TravellerPreferences> everyone) {
        var modes = EnumSet.allOf(TravelMode.class);
        for (var preferences : everyone) {
            var accepted = RecommendationFilters.allowedModes(preferences.travelModes());
            if (!accepted.isEmpty())
                modes.retainAll(accepted);
        }
        return modes;
    }

    public static TravellerPreferences combine(List<TravellerPreferences> everyone) {
        // Pace and travellingWith are left empty: members' answers can contradict each other, so there's no group value.
        return new TravellerPreferences(
                union(everyone, TravellerPreferences::interests),
                cuisinesInTurn(everyone),
                strictestDiet(everyone),
                null,
                lowestBudget(everyone),
                everyone.stream().map(TravellerPreferences::maxWalkingMinutes).filter(Objects::nonNull)
                        .min(Comparator.naturalOrder()).orElse(null),
                travelModes(everyone),
                union(everyone, TravellerPreferences::avoid),
                null);
    }

    private static List<String> union(List<TravellerPreferences> everyone, Function<TravellerPreferences, List<String>> field) {
        var combined = everyone.stream().map(field).filter(Objects::nonNull).flatMap(List::stream).distinct().toList();
        return combined.isEmpty() ? null : combined;
    }

    // Only the first few cuisines are searched, so everyone's first comes before anyone's second.
    private static List<String> cuisinesInTurn(List<TravellerPreferences> everyone) {
        var lists = everyone.stream().map(TravellerPreferences::cuisines).filter(Objects::nonNull).toList();
        int longest = lists.stream().mapToInt(List::size).max().orElse(0);
        var cuisines = new LinkedHashMap<String, String>();
        for (int turn = 0; turn < longest; turn++) {
            for (var list : lists) {
                if (turn < list.size())
                    cuisines.putIfAbsent(list.get(turn).toLowerCase(Locale.ROOT), list.get(turn));
            }
        }
        return cuisines.isEmpty() ? null : List.copyOf(cuisines.values());
    }

    private static String strictestDiet(List<TravellerPreferences> everyone) {
        var diets = everyone.stream().map(TravellerPreferences::diet).toList();
        if (diets.contains("vegan"))
            return "vegan";
        return diets.contains("vegetarian") ? "vegetarian" : null;
    }

    private static String lowestBudget(List<TravellerPreferences> everyone) {
        return everyone.stream().map(TravellerPreferences::budget).filter(Objects::nonNull)
                .min(Comparator.comparingInt(BUDGETS_LOWEST_FIRST::indexOf)).orElse(null);
    }

    private static List<String> travelModes(List<TravellerPreferences> everyone) {
        var shared = sharedModes(everyone);
        if (shared.size() == TravelMode.values().length)
            return null;
        // Walking first: a search uses the first mode in the list.
        return Stream.of(TravelMode.WALK, TravelMode.TRANSIT, TravelMode.DRIVE).filter(shared::contains).map(mode -> switch (mode) {
            case WALK -> "walking";
            case TRANSIT -> "transit";
            case DRIVE -> "taxi";
        }).toList();
    }
}
