package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.ArrayList;

/** Hard filters. Closed or unreachable places are handled by the Explore checks; unknown facts are never filtered on. */
public final class RecommendationFilters {
    public enum Reason { HIDDEN, ALREADY_PLANNED, AVOIDED, DIET, TOO_MUCH_WALKING, TRAVEL_MODE, ABOVE_BUDGET }

    private RecommendationFilters() {}

    /** Used when the traveller set no limit; a limit they set always wins. */
    public static final int DEFAULT_MAX_WALKING_MINUTES = 45;

    public static boolean walkLongerThan(RouteEstimate route, int limitMinutes) {
        return route != null && route.mode() == TravelMode.WALK && route.departureAt() != null && route.arrivalAt() != null
                && Duration.between(route.departureAt(), route.arrivalAt()).toSeconds() > limitMinutes * 60L;
    }

    public static Reason removalReason(PlaceCandidate place, RecommendationContext context) {
        if (context.hiddenPlaceIds().contains(place.id())) return Reason.HIDDEN;
        if (context.plannedPlaceIds().contains(place.id())) return Reason.ALREADY_PLANNED;
        var preferences = context.preferences();
        if (context.avoidedTypes().matches(place)) return Reason.AVOIDED;
        if (DietRules.removes(preferences.diet(), place)) return Reason.DIET;
        if (BudgetRule.aboveBudget(preferences.budget(), place)) return Reason.ABOVE_BUDGET;
        return null;
    }

    public static Set<TravelMode> allowedModes(List<String> travelModes) {
        Set<TravelMode> modes = EnumSet.noneOf(TravelMode.class);
        for (String mode : travelModes == null ? List.<String>of() : travelModes) {
            switch (mode) {
                case "walking" -> modes.add(TravelMode.WALK);
                case "transit" -> modes.add(TravelMode.TRANSIT);
                case "taxi", "car" -> modes.add(TravelMode.DRIVE);
                default -> { }
            }
        }
        return modes;
    }

    public static List<String> modesNotApplied(List<String> travelModes) {
        List<String> notApplied = new ArrayList<>();
        for (String mode : travelModes == null ? List.<String>of() : travelModes) {
            if (!List.of("walking", "transit", "taxi", "car").contains(mode)) notApplied.add(mode);
        }
        return notApplied;
    }

    public static Reason routeReason(RouteEstimate route, TravellerPreferences preferences) {
        if (route == null) return null;
        Set<TravelMode> allowed = allowedModes(preferences.travelModes());
        if (!allowed.isEmpty() && !allowed.contains(route.mode())) return Reason.TRAVEL_MODE;
        Integer limit = preferences.maxWalkingMinutes();
        if (limit != null && walkLongerThan(route, limit)) return Reason.TOO_MUCH_WALKING;
        return null;
    }

    /** Deliberately generous, so a straight line is never shorter than a real walk. */
    public static final int WALKING_METRES_PER_MINUTE = 85;

    /** A straight line is never longer than the walk, so a place beyond this can never fit. */
    public static Integer walkingReachMetres(TravellerPreferences preferences, TravelMode mode) {
        Integer limit = walkingOnlyLimit(preferences);
        return limit == null || mode != TravelMode.WALK ? null : limit * WALKING_METRES_PER_MINUTE;
    }

    public static Integer walkingOnlyLimit(TravellerPreferences preferences) {
        Integer limit = preferences.maxWalkingMinutes();
        if (limit == null) return null;
        Set<TravelMode> allowed = allowedModes(preferences.travelModes());
        return allowed.isEmpty() || allowed.equals(Set.of(TravelMode.WALK)) ? limit : null;
    }
}
