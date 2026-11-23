package com.ishita.tripcoordinatorplatform.preferences;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The four budget levels a traveller can pick: "budget" (On a budget, up to $), "sensible" (Sensibly priced, up to $$), "upscale"
 * (Upscale, up to $$$) and "luxury" (Luxury, any price). Older saved preferences used low, medium and high; those words are read as
 * sensible, upscale and luxury, so nothing saved earlier changes meaning, and only the new words are saved from now on.
 */
public final class Budgets {
    public static final Set<String> LEVELS = Set.of("budget", "sensible", "upscale", "luxury");

    private static final Map<String, String> OLD_WORDS = Map.of("low", "sensible", "medium", "upscale", "high", "luxury");

    private Budgets() {}

    public static String current(String value) {
        if (value == null) return null;
        String old = OLD_WORDS.get(value.trim().toLowerCase(Locale.ROOT));
        return old != null ? old : value;
    }
}
