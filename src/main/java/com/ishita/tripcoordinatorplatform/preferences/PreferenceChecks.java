package com.ishita.tripcoordinatorplatform.preferences;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks and tidies what a traveller sends: fixed choices must be from the allowed lists, free text is trimmed and kept short.
 * Every refusal is a plain sentence the screen can show as it is.
 */
public final class PreferenceChecks {
    public static final Set<String> INTERESTS = Set.of("culture", "history", "food", "markets", "nature", "outdoors", "art",
            "nightlife", "shopping", "relaxation");
    static final Set<String> DIETS = Set.of("none", "vegetarian", "vegan");
    static final Set<String> PACES = Set.of("relaxed", "balanced", "packed");
    static final Set<String> BUDGETS = Set.of("low", "medium", "high");
    static final Set<String> TRAVEL_MODES = Set.of("walking", "transit", "taxi", "car", "bike");
    static final Set<String> COMPANIONS = Set.of("solo", "partner", "kids", "parents", "friends");
    static final int MOST_ITEMS = 10;
    static final int LONGEST_TEXT = 40;
    static final int MOST_WALKING_MINUTES = 240;

    private PreferenceChecks() {}

    /** Returns the tidied preferences, or throws IllegalArgumentException saying what to fix. */
    public static TravellerPreferences check(TravellerPreferences sent, boolean forOneTrip) {
        if (sent == null)
            throw new IllegalArgumentException("Send your preferences in the request.");
        if (!forOneTrip && sent.travellingWith() != null)
            throw new IllegalArgumentException("Who you are travelling with is set for a trip, not in your own preferences.");
        return new TravellerPreferences(
                fixedList("interests", sent.interests(), INTERESTS),
                freeList("cuisines", sent.cuisines()),
                choice("diet", sent.diet(), DIETS),
                choice("pace", sent.pace(), PACES),
                choice("budget", sent.budget(), BUDGETS),
                walking(sent.maxWalkingMinutes()),
                fixedList("travelModes", sent.travelModes(), TRAVEL_MODES),
                freeList("avoid", sent.avoid()),
                choice("travellingWith", sent.travellingWith(), COMPANIONS));
    }

    private static String choice(String field, String value, Set<String> allowed) {
        if (value == null)
            return null;
        String tidy = value.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(tidy))
            throw new IllegalArgumentException("'" + value + "' is not a choice for " + field + ". Use one of: " + sorted(allowed) + ".");
        return tidy;
    }

    private static List<String> fixedList(String field, List<String> values, Set<String> allowed) {
        if (values == null)
            return null;
        Set<String> tidy = new LinkedHashSet<>();
        for (String value : values)
            tidy.add(choice(field, value, allowed));
        return limited(field, tidy);
    }

    private static List<String> freeList(String field, List<String> values) {
        if (values == null)
            return null;
        Set<String> tidy = new LinkedHashSet<>();
        for (String value : values)
            tidy.add(shortText(field, value));
        return limited(field, tidy);
    }

    private static String shortText(String field, String value) {
        String tidy = value == null ? "" : value.trim();
        if (tidy.isEmpty() || tidy.length() > LONGEST_TEXT)
            throw new IllegalArgumentException("Each item in " + field + " must be 1 to " + LONGEST_TEXT + " characters.");
        return tidy;
    }

    private static List<String> limited(String field, Set<String> tidy) {
        if (tidy.size() > MOST_ITEMS)
            throw new IllegalArgumentException("Choose at most " + MOST_ITEMS + " items for " + field + ".");
        return new ArrayList<>(tidy);
    }

    private static Integer walking(Integer minutes) {
        if (minutes != null && (minutes < 5 || minutes > MOST_WALKING_MINUTES))
            throw new IllegalArgumentException("Walking time must be between 5 and " + MOST_WALKING_MINUTES + " minutes.");
        return minutes;
    }

    private static List<String> sorted(Set<String> allowed) {
        return allowed.stream().sorted().toList();
    }
}
