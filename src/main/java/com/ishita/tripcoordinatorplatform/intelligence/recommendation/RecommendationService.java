package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.feedback.RecommendationFeedbackService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.PlaceKinds;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferencesService;
import com.ishita.tripcoordinatorplatform.repository.ActivityRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Profile("!document-worker")
@Service
public class RecommendationService {
    private final TravellerPreferencesService preferences;
    private final RecommendationFeedbackService feedback;
    private final ActivityRepository activities;

    public RecommendationService(TravellerPreferencesService preferences, RecommendationFeedbackService feedback,
            ActivityRepository activities) {
        this.preferences = preferences;
        this.feedback = feedback;
        this.activities = activities;
    }

    public RecommendationContext contextFor(Long tripId, Long userId, boolean usePreferences) {
        Set<String> hidden = new HashSet<>(feedback.placesToHide(tripId, userId));
        Set<String> planned = new HashSet<>(activities.placeIdsOnTrip(tripId));
        TravellerPreferences effective = usePreferences ? preferences.effective(tripId, userId) : TravellerPreferences.empty();
        return new RecommendationContext(effective, hidden, planned, usePreferences && hasAny(effective));
    }

    /** A place any one of them has hidden stays hidden for the group. */
    public RecommendationContext contextForGroup(Long tripId, List<Long> userIds, TravellerPreferences combined) {
        Set<String> hidden = userIds.stream().flatMap(userId -> feedback.placesToHide(tripId, userId).stream())
                .collect(Collectors.toSet());
        Set<String> planned = new HashSet<>(activities.placeIdsOnTrip(tripId));
        return new RecommendationContext(combined, hidden, planned, hasAny(combined));
    }

    static boolean hasAny(TravellerPreferences prefs) {
        return notEmpty(prefs.interests()) || notEmpty(prefs.cuisines()) || prefs.diet() != null || prefs.pace() != null
                || prefs.budget() != null || prefs.maxWalkingMinutes() != null || notEmpty(prefs.travelModes())
                || notEmpty(prefs.avoid()) || prefs.travellingWith() != null;
    }

    private static boolean notEmpty(List<?> list) {
        return list != null && !list.isEmpty();
    }

    private static List<String> cuisineNotices(RecommendationContext context, List<PlaceCandidate> shown) {
        boolean walking = RecommendationFilters.walkingOnlyLimit(context.preferences()) != null;
        List<String> notices = new ArrayList<>();
        context.cuisineSearches().forEach((query, cuisine) -> {
            boolean met = shown.stream().anyMatch(place -> context.notesSearchesFor(place.id()).contains(query));
            // Already listed in the beyond-limit line.
            boolean tooFar = context.beyondLimit().stream().anyMatch(left -> context.notesSearchesFor(left.place().id()).contains(query));
            if (tooFar) return;
            // Say nothing when some places were never checked.
            if (!met && !context.trail().leftUnchecked(query)) notices.add("No " + cuisine + " places " + (walking
                ? "within your walking limit" : "near your starting point")
                    + " fit this time.");
        });
        return notices;
    }

    private static List<String> avoidNotices(RecommendationContext context) {
        List<String> lines = new ArrayList<>();
        if (context.avoidNotApplied()) {
            lines.add("Your list of things to avoid couldn't be applied to this search.");
            return lines;
        }
        var avoided = context.avoidedTypes();
        if (avoided.partlyUnmatched()) lines.add("Part of your things to avoid matched no kind of place, so it wasn't used.");
        return lines;
    }

    private static List<RecommendationNotes.HiddenByAvoid> hiddenByAvoid(RecommendationContext context) {
        return context.avoidedPlaces().stream().map(place -> new RecommendationNotes.HiddenByAvoid(place.id(), place.name(),
                place.primaryType() == null ? "" : place.primaryType().replace('_', ' '))).toList();
    }

    static RecommendationNotes.BeyondLimit beyondLimit(RecommendationContext context, List<PlaceCandidate> shown) {
        var shownIds = shown.stream().map(PlaceCandidate::id).collect(Collectors.toSet());
        var left = context.beyondLimit().stream().filter(item -> !shownIds.contains(item.place().id()))
                .filter(item -> minutesOf(item.route()) != null)
                .sorted(Comparator.comparing(item -> minutesOf(item.route()))).toList();
        if (left.isEmpty()) return null;
        Integer own = context.preferences().maxWalkingMinutes();
        int walkingLimit = own != null ? own : RecommendationFilters.DEFAULT_MAX_WALKING_MINUTES;
        boolean walkingLimitApplies = left.stream().anyMatch(item -> RecommendationFilters.walkLongerThan(item.route(), walkingLimit));
        var places = left.stream().map(item -> new RecommendationNotes.BeyondLimit.Place(item.place().name(),
                item.place().primaryType() == null ? "" : item.place().primaryType().replace('_', ' '), minutesOf(item.route()),
                item.route().mode().name().toLowerCase(Locale.ROOT))).toList();
        return new RecommendationNotes.BeyondLimit(walkingLimitApplies ? walkingLimit : null, places);
    }

    private static Long minutesOf(RouteEstimate route) {
        if (route == null || route.departureAt() == null || route.arrivalAt() == null) return null;
        return (Duration.between(route.departureAt(), route.arrivalAt()).toSeconds() + 59) / 60;
    }

    private static List<String> notices(RecommendationContext context, List<PlaceCandidate> shown) {
        List<String> notices = new ArrayList<>(cuisineNotices(context, shown));
        if (context.notesNotUsed()) notices.add("Your trip notes couldn't be used for this search.");
        notices.addAll(avoidNotices(context));
        return notices;
    }

    public int searchRadiusFor(RecommendationContext context, TravelMode mode, int radiusMeters) {
        Integer reach = RecommendationFilters.walkingReachMetres(context.preferences(), mode);
        return reach == null ? radiusMeters : Math.min(radiusMeters, reach);
    }
    /** A very long walk is left out even when the traveller set no limit. */
    public boolean breaksTravelLimits(RecommendationContext context, RouteEstimate route) {
        if (context.preferencesUsed()) {
            if (RecommendationFilters.routeReason(route, context.preferences()) != null) {
                context.countRemovedByPreferences();
                return true;
            }
            if (context.preferences().maxWalkingMinutes() != null) return false;
        }
        return RecommendationFilters.walkLongerThan(route, RecommendationFilters.DEFAULT_MAX_WALKING_MINUTES);
    }

    /** Null when preferences are off. Only the traveller's own words, never an identity. */
    public String savedPreferencesLine(RecommendationContext context) {
        if (!context.preferencesUsed()) return null;
        var prefs = context.preferences();
        List<String> parts = new ArrayList<>();
        if (notEmpty(prefs.interests())) parts.add("interests: " + String.join(", ", prefs.interests()));
        if (notEmpty(prefs.cuisines())) parts.add("favourite cuisines: " + String.join(", ", prefs.cuisines()));
        if (prefs.diet() != null) parts.add("diet: " + prefs.diet());
        if (prefs.pace() != null) parts.add("pace: " + prefs.pace());
        if (prefs.budget() != null) parts.add("budget: " + prefs.budget());
        if (prefs.travellingWith() != null) parts.add("travelling with: " + prefs.travellingWith());
        if (notEmpty(prefs.avoid())) parts.add("things to avoid: " + String.join(", ", prefs.avoid()));
        return parts.isEmpty() ? null : "Saved preferences: " + String.join("; ", parts);
    }

    public RecommendationNotes notes(RecommendationContext context, List<PlaceCandidate> shown, Map<String, String> aiNotes,
            List<VisitFeasibility> leftOut, boolean aiChoseSentences) {
        var leftOutByNotes = leftOut.stream()
                .map(candidate -> new RecommendationNotes.LeftOutByNotes(candidate, aiNotes.get(candidate.place().id()))).toList();
        Map<String, RecommendationNotes.PlaceFit> fits = new LinkedHashMap<>();
        var prefs = context.preferences();
        Map<String, SearchPurpose> foundFor = context.foundForPurposes();
        var wishSet = new HashSet<>(context.wishes());
        List<String> avoidedKinds = context.avoidNotApplied() ? List.of() : List.copyOf(context.avoidedTypes().plainWords());
        for (PlaceCandidate place : shown) {
            fits.put(place.id(), new RecommendationNotes.PlaceFit(
                    InterestSearchMap.interestsFitting(prefs.interests(), place), DietRules.noteFor(prefs.diet(), place),
                    aiNotes.get(place.id()), aiChoseSentences, context.foundByNotesSearch(place.id()),
                    PlaceKinds.kindOf(place, foundFor), PlaceKinds.kindLimit(place, wishSet, foundFor)));
        }
        return new RecommendationNotes(context.preferencesUsed(), fits, RecommendationFilters.modesNotApplied(prefs.travelModes()),
                context.removedByPreferences(), context.searchSource(), leftOutByNotes, notices(context, shown), hiddenByAvoid(context),
                beyondLimit(context, shown), avoidedKinds);
    }
}
