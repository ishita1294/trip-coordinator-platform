package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.AreaTypes;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Profile("!document-worker")
@Service
public class CandidatePool {
    /** Below this many reviews a place is probably a stray entry. */
    static final int MIN_REVIEWS = 20;
    private static final Logger LOG = LoggerFactory.getLogger(CandidatePool.class);
    static final int RESERVED_PER_NOTES_SEARCH = 3;

    /** Dropped only when Google names the start's neighbourhood and the card has that exact name; nothing is guessed. */
    public List<PlaceCandidate> dropAreaOfTheStart(RecommendationContext context, List<PlaceCandidate> pool) {
        String here = context.startNeighbourhood();
        String startId = context.startPlaceId();
        List<PlaceCandidate> kept = new ArrayList<>();
        for (PlaceCandidate place : pool) {
            if (startId != null && startId.equals(place.id())) context.trail().drop(place.id(), "this is where you start");
            else if (isAreaNamed(place, here)) context.trail().drop(place.id(), "you're already in this area");
            else kept.add(place);
        }
        return kept;
    }

    private static boolean isAreaNamed(PlaceCandidate place, String neighbourhood) {
        return neighbourhood != null && !neighbourhood.isBlank() && AreaTypes.isArea(place)
                && neighbourhood.trim().equalsIgnoreCase(String.valueOf(place.name()).trim());
    }

    public List<PlaceCandidate> dropClosedForWholeWindow(RecommendationContext context, List<PlaceCandidate> pool, Instant start,
            Instant end) {
        List<PlaceCandidate> kept = new ArrayList<>();
        for (PlaceCandidate place : pool) {
            if (closedForWholeWindow(place, start, end)) context.trail().drop(place.id(), "closed for your whole free time");
            else kept.add(place);
        }
        return kept;
    }

    private static boolean closedForWholeWindow(PlaceCandidate place, Instant start, Instant end) {
        var hours = place.hours();
        if (hours == null || hours.coverageStart().isAfter(start) || hours.coverageEnd().isBefore(end)) return false;
        return hours.intervals().stream().noneMatch(i -> i.opensAt().isBefore(end) && i.closesAt().isAfter(start));
    }

    /** Runs before the pool cut and any route call, so far places cost nothing. */
    public List<PlaceCandidate> dropTooFarToWalk(RecommendationContext context, Coordinates origin, List<PlaceCandidate> pool,
            TravelMode mode) {
        Integer reach = RecommendationFilters.walkingReachMetres(context.preferences(), mode);
        if (reach == null) return pool;
        String reason = "too far to walk in " + context.preferences().maxWalkingMinutes() + " min";
        List<PlaceCandidate> kept = new ArrayList<>();
        for (PlaceCandidate place : pool) {
            if (origin.distanceMetersTo(place.coordinates()) > reach) context.trail().drop(place.id(), reason);
            else kept.add(place);
        }
        return kept;
    }

    public List<PlaceCandidate> cutPool(RecommendationContext context, List<PlaceCandidate> ordered, int limit) {
        List<PlaceCandidate> kept = ordered.size() <= limit ? ordered : cut(context, ordered, limit);
        if (!context.wishes().isEmpty()) logPool(context, kept, limit);
        return kept;
    }

    private List<PlaceCandidate> cut(RecommendationContext context, List<PlaceCandidate> ordered, int limit) {
        var chosen = context.wishes().isEmpty() ? reservePerSearch(context, ordered, limit) : shareAcrossWishes(context, ordered, limit);
        var kept = ordered.stream().filter(place -> chosen.contains(place.id())).toList();
        var left = ordered.stream().filter(place -> !chosen.contains(place.id())).toList();
        left.forEach(place -> context.trail().drop(place.id(), PlaceTrail.Cause.POOL_CUT, "pool cut at " + limit + " places"));
        // Kept so "Explore more places" can still offer them.
        context.rememberCutOff(left.stream().map(PlaceCandidate::id).toList());
        return kept;
    }

    private static Set<String> reservePerSearch(RecommendationContext context, List<PlaceCandidate> ordered, int limit) {
        var chosen = new LinkedHashSet<String>();
        var queries = new LinkedHashSet<String>();
        ordered.forEach(place -> queries.addAll(context.notesSearchesFor(place.id())));
        for (String query : queries) {
            ordered.stream().filter(place -> context.notesSearchesFor(place.id()).contains(query) && !chosen.contains(place.id()))
                    .limit(RESERVED_PER_NOTES_SEARCH).forEach(place -> { if (chosen.size() < limit) chosen.add(place.id()); });
        }
        for (PlaceCandidate place : ordered) if (chosen.size() < limit) chosen.add(place.id());
        return chosen;
    }

    // TODO: refill a ticked interest's share when its places drop out after the pool is cut.
    private static Set<String> shareAcrossWishes(RecommendationContext context, List<PlaceCandidate> ordered, int limit) {
        var chosen = new LinkedHashSet<String>();
        var shares = new ArrayList<List<String>>();
        context.tickedSearches().forEach(search -> shares.add(List.of(search)));
        context.wishes().forEach(wish -> shares.add(context.searchesOf(wish)));
        for (boolean added = true; added && chosen.size() < limit;) {
            added = false;
            for (List<String> searches : shares) {
                var next = nextForShare(context, ordered, chosen, searches);
                if (next.isPresent() && chosen.size() < limit) {
                    chosen.add(next.get());
                    added = true;
                }
            }
        }
        for (PlaceCandidate place : ordered) if (chosen.size() < limit) chosen.add(place.id());
        return chosen;
    }

    private static Optional<String> nextForShare(RecommendationContext context, List<PlaceCandidate> ordered,
            Set<String> chosen, List<String> shareSearches) {
        var searches = new ArrayList<>(shareSearches);
        searches.sort(Comparator.comparingLong(search -> ordered.stream()
                .filter(place -> chosen.contains(place.id()) && context.notesSearchesFor(place.id()).contains(search)).count()));
        for (String search : searches) {
            var mainTypes = context.tickedTypesOf(search);
            var next = ordered.stream()
                    .filter(place -> !chosen.contains(place.id()) && context.notesSearchesFor(place.id()).contains(search))
                    .sorted(Comparator.comparing(place -> !mainTypes.contains(place.primaryType()))).findFirst();
            if (next.isPresent()) return next.map(PlaceCandidate::id);
        }
        return Optional.empty();
    }

    private static void logPool(RecommendationContext context, List<PlaceCandidate> kept, int limit) {
        Map<SearchPurpose, Long> perWish = new LinkedHashMap<>();
        for (SearchPurpose wish : context.wishes())
            perWish.put(wish, kept.stream().filter(place -> context.wishesOf(place.id()).contains(wish)).count());
        Map<String, Long> perTicked = new LinkedHashMap<>();
        for (String search : context.tickedSearches())
            perTicked.put(search, kept.stream().filter(place -> context.notesSearchesFor(place.id()).contains(search)).count());
        LOG.info("RECOMMENDATIONS pool: limit={}, kept={}, perWish={}, perTicked={}", limit, kept.size(), perWish, perTicked);
    }

    public List<PlaceCandidate> shape(RecommendationContext context, List<PlaceCandidate> pool,
            ToDoubleFunction<PlaceCandidate> practicalScore) {
        Map<String, PlaceCandidate> kept = new LinkedHashMap<>();
        for (PlaceCandidate place : pool) {
            var reason = RecommendationFilters.removalReason(place, context);
            if (reason == null) kept.putIfAbsent(place.id(), place);
            else {
                if (reason == RecommendationFilters.Reason.AVOIDED) context.rememberAvoidedPlace(place);
                context.trail().drop(place.id(), reason == RecommendationFilters.Reason.ABOVE_BUDGET ? "above your budget"
                        : "preferences (" + reason.name().toLowerCase() + ")");
                if (isPreference(reason)) context.countRemovedByPreferences();
            }
        }
        var prefs = context.preferences();
        var ordered = kept.values().stream()
                .sorted(Comparator.comparingDouble((PlaceCandidate place) -> -(practicalScore.applyAsDouble(place)
                        + PreferenceScore.of(place, prefs, context.cuisineTypes())
                        + BudgetRule.lift(prefs.budget(), place)
                        + PreferenceScore.notesSearchBoost(context, place))))
                .toList();
        var afterStray = withoutStrayEntries(ordered);
        var stillThere = afterStray.stream().map(PlaceCandidate::id).collect(Collectors.toSet());
        ordered.stream().filter(place -> !stillThere.contains(place.id()))
                .forEach(place -> context.trail().drop(place.id(), "review rule (fewer than " + MIN_REVIEWS + " reviews)"));
        return afterStray;
    }

    /** Areas are exempt (Google gives them few reviews); never leaves the list empty. */
    static List<PlaceCandidate> withoutStrayEntries(List<PlaceCandidate> ordered) {
        boolean established = ordered.stream().anyMatch(CandidatePool::hasEnoughReviews);
        if (!established) return ordered;
        return ordered.stream().filter(place -> hasEnoughReviews(place) || AreaTypes.isArea(place)).toList();
    }

    private static boolean hasEnoughReviews(PlaceCandidate place) {
        return place.reviewCount() != null && place.reviewCount() >= MIN_REVIEWS;
    }

    private static boolean isPreference(RecommendationFilters.Reason reason) {
        return reason != RecommendationFilters.Reason.HIDDEN && reason != RecommendationFilters.Reason.ALREADY_PLANNED;
    }
}
