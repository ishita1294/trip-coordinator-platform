package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;

/** Places with no price (parks, landmarks) are never touched; luxury or no budget removes nothing. */
final class BudgetRule {
    static final double LIFT = 0.3;

    private BudgetRule() {}

    static boolean aboveBudget(String budget, PlaceCandidate place) {
        String level = place.priceLevel();
        if (level == null || budget == null) return false;
        return switch (budget) {
            case "budget" -> level.equals("PRICE_LEVEL_MODERATE") || level.equals("PRICE_LEVEL_EXPENSIVE")
                    || level.equals("PRICE_LEVEL_VERY_EXPENSIVE");
            case "sensible" -> level.equals("PRICE_LEVEL_EXPENSIVE") || level.equals("PRICE_LEVEL_VERY_EXPENSIVE");
            case "upscale" -> level.equals("PRICE_LEVEL_VERY_EXPENSIVE");
            default -> false;
        };
    }

    static double lift(String budget, PlaceCandidate place) {
        boolean cheap = "PRICE_LEVEL_FREE".equals(place.priceLevel()) || "PRICE_LEVEL_INEXPENSIVE".equals(place.priceLevel());
        return ("budget".equals(budget) || "sensible".equals(budget)) && cheap ? LIFT : 0;
    }
}
