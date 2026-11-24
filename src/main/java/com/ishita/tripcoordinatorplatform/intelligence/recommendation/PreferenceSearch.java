package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.AreaTypes;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.places.TextSearchTrace;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** The AI only proposes search words; every filter and score here is plain code. */
@Profile("!document-worker")
@Service
public class PreferenceSearch {
    static final int EXTRA_PLACES_PER_SEARCH = 10;
    private static final Logger LOG = LoggerFactory.getLogger(PreferenceSearch.class);
    private final AiSearchProposer aiSearches;

    public PreferenceSearch(AiSearchProposer aiSearches) {
        this.aiSearches = aiSearches;
    }

    public AiSearchProposer.Ideas searchIdeas(RecommendationContext context, String tripNotes, Long tripId, Long travellerId) {
        if (!context.preferencesUsed()) return AiSearchProposer.Ideas.none("preferences are not in use");
        return aiSearches.proposeRemembered(tripId, travellerId, context.preferences(), tripNotes, context.area(),
                context.startName());
    }

    public List<PlaceCandidate> extraPlaces(RecommendationContext context, PlacesProvider places, Coordinates origin,
            ExplorePreference requested, int radiusMeters, String tripNotes, AiSearchProposer.Ideas ideas, boolean baseForWishes) {
        if (!context.preferencesUsed()) return List.of();
        List<PlaceCandidate> found = new ArrayList<>();
        context.rememberAvoided(ideas.avoided(), context.preferences().avoid());
        context.rememberCuisineTypes(ideas.cuisineTypes());
        if (ideas.ideas().isEmpty() && tripNotes != null && !tripNotes.isBlank()) context.rememberNotesNotUsed();
        int textRoom = 0;
        List<SearchIdea> cuisines = cuisineSearches(context, requested);
        for (SearchIdea cuisine : cuisines) found.addAll(runTextSearch(context, places, origin, radiusMeters, cuisine));
        List<SearchIdea> textSearches = ideas.ideas().stream().filter(idea -> cuisines.stream()
                .noneMatch(own -> own.query().equalsIgnoreCase(idea.query()))).toList();
        String source = "ai";
        SearchSelection.Choice choice = null;
        if (!textSearches.isEmpty()) {
            choice = SearchSelection.choose(textSearches, ideas.wishes(), requested, context.avoidedTypes(),
                    !baseForWishes && requested == ExplorePreference.ANYTHING, cuisines.size(),
                    SearchSelection.tickedWishes(context.preferences().interests(), ideas.wishes(), requested));
            textRoom = MAX_TEXT_SEARCHES - cuisines.size() - choice.searches().size();
            textSearches = choice.searches();
        }
        if (!textSearches.isEmpty() || choice != null) {
            context.useSearchSource(source);
            List<SearchIdea> empty = new ArrayList<>();
            for (SearchIdea idea : textSearches) {
                var hits = runTextSearch(context, places, origin, radiusMeters, idea);
                found.addAll(hits);
                if (hits.isEmpty() && choice != null) empty.add(idea);
            }
            if (choice != null) {
                found.addAll(replaceEmptySearches(context, places, origin, radiusMeters, choice, empty, textRoom));
                if (baseForWishes) {
                    List<SearchPurpose> wishList = new ArrayList<>(choice.wishes());
                    if (!cuisines.isEmpty() && !wishList.contains(SearchPurpose.FOOD_OR_DRINK)) wishList.add(SearchPurpose.FOOD_OR_DRINK);
                    context.rememberWishes(wishList);
                    var ticked = SearchSelection.tickedSearches(context.preferences().interests(), ideas.wishes(), requested);
                    // A ticked-only wish is searched by its own interest, not by category.
                    var addedForTicked = new ArrayList<>(SearchSelection.tickedWishes(context.preferences().interests(), ideas.wishes(),
                            requested));
                    addedForTicked.removeAll(ideas.wishes());
                    wishList.removeAll(addedForTicked);
                    for (var base : SearchSelection.baseSearches(wishList, typesOfKeptSearches(choice.searches()), ticked))
                        found.addAll(runFillIn(context, places, origin, radiusMeters, base, "base",
                                ticked.contains(base)));
                }
                for (var fillIn : choice.fillIns())
                    found.addAll(runFillIn(context, places, origin, radiusMeters, fillIn, "fill-in", false));
                logChoice(choice);
            }
        } else if (requested == ExplorePreference.ANYTHING) {
            var searches = InterestSearchMap.searchesFor(context.preferences().interests(), InterestSearchMap.MAX_SEARCHES);
            source = searches.isEmpty() ? "none" : "interests";
            if (!searches.isEmpty()) context.useSearchSource("interests");
            searches.forEach(kind -> found.addAll(traceNearby(context, "interest nearby " + kind, kind.toString(),
                    () -> safely(() -> places.nearby(origin, kind, radiusMeters, EXTRA_PLACES_PER_SEARCH)))));
        } else {
            source = "none";
        }
        LOG.info("RECOMMENDATIONS searches: source={}, textSearches={}, aiIdeas={}", source,
                textSearches.stream().map(PreferenceSearch::label).toList(),
                ideas.queries().isEmpty() ? "none: " + ideas.emptyReason() : "used");
        return found;
    }

    static final int MAX_REPLACEMENTS = 2;

    static final int MAX_TEXT_SEARCHES = 6;

    private List<PlaceCandidate> replaceEmptySearches(RecommendationContext context, PlacesProvider places, Coordinates origin,
            int radiusMeters, SearchSelection.Choice choice, List<SearchIdea> empty, int room) {
        List<SearchIdea> spare = choice.leftOut().stream().filter(SearchSelection.LeftOut::canStandIn)
                .map(SearchSelection.LeftOut::idea).collect(Collectors.toCollection(ArrayList::new));
        List<PlaceCandidate> found = new ArrayList<>();
        List<SearchIdea> queue = new ArrayList<>(empty);
        for (int replaced = 0; replaced < Math.min(MAX_REPLACEMENTS, room) && !queue.isEmpty();) {
            SearchIdea gone = queue.removeFirst();
            var next = spare.stream().filter(idea -> idea.purpose() == gone.purpose()).findFirst();
            if (next.isEmpty()) continue;
            spare.remove(next.get());
            replaced++;
            LOG.info("RECOMMENDATIONS replaced {} (nothing within reach) with {}", gone.query(), next.get().query());
            var hits = runTextSearch(context, places, origin, radiusMeters, next.get());
            found.addAll(hits);
            if (hits.isEmpty()) queue.add(next.get());
        }
        return found;
    }

    public static List<PlaceCandidate> traceNearby(RecommendationContext context, String key, String kind,
            Supplier<List<PlaceCandidate>> search) {
        context.trail().beginNearby(key, kind);
        TextSearchTrace.begin((id, primary, types, dropped) -> context.trail().result(key, id, primary, types, dropped));
        try {
            List<PlaceCandidate> hits = search.get();
            for (PlaceCandidate place : hits) {
                context.trail().price(place.id(), place.priceLevel());
                context.trail().result(key, place.id(), place.primaryType(), place.types(), null);
            }
            return hits;
        } finally {
            TextSearchTrace.end();
        }
    }

    private List<PlaceCandidate> runFillIn(RecommendationContext context, PlacesProvider places, Coordinates origin,
            int radiusMeters, SearchSelection.FillIn fillIn, String role, boolean forTicked) {
        ExplorePreference category = fillIn.category();
        String wishNames = fillIn.wishes().stream().map(Enum::name).collect(Collectors.joining(" and "));
        String name = (forTicked ? "ticked nearby " : "nearby ") + category + " for " + wishNames;
        context.rememberSearchWishes(name, fillIn.wishes());
        if (forTicked) context.rememberTickedSearch(name, fillIn.types());
        boolean forSights = fillIn.wishes().contains(SearchPurpose.SIGHT) || fillIn.wishes().contains(SearchPurpose.AREA);
        List<PlaceCandidate> hits = traceNearby(context, name, category + " " + role + " for " + wishNames,
                () -> safely(() -> fillIn.types().isEmpty()
                        ? places.nearby(origin, category, radiusMeters, EXTRA_PLACES_PER_SEARCH)
                        : places.nearbyOfTypes(origin, category, fillIn.types(), radiusMeters, EXTRA_PLACES_PER_SEARCH)));
        for (PlaceCandidate place : hits) {
            context.rememberFoundByNotesSearch(place.id(), name);
            if (forSights) context.rememberFoundBySightSearch(place.id());
        }
        return hits;
    }

    private static Map<SearchPurpose, List<String>> typesOfKeptSearches(List<SearchIdea> kept) {
        Map<SearchPurpose, List<String>> types = new LinkedHashMap<>();
        for (SearchIdea idea : kept) {
            if (idea.placeType() == null || !idea.purpose().allowedTypes().contains(idea.placeType())) continue;
            var list = types.computeIfAbsent(idea.purpose(), key -> new ArrayList<>());
            if (!list.contains(idea.placeType())) list.add(idea.placeType());
        }
        return types;
    }

    static final int MAX_CUISINES = 2;

    /** The words come only from the traveller; nothing is added. */
    private static List<SearchIdea> cuisineSearches(RecommendationContext context, ExplorePreference requested) {
        if (requested != ExplorePreference.ANYTHING && requested != ExplorePreference.FOOD) return List.of();
        var prefs = context.preferences();
        List<SearchIdea> found = new ArrayList<>();
        for (String cuisine : prefs.cuisines() == null ? List.<String>of() : prefs.cuisines()) {
            String word = cuisine == null ? "" : cuisine.trim().replaceAll("\\s+", " ");
            if (word.isEmpty() || word.length() > 30 || found.size() >= MAX_CUISINES) continue;
            String diet = prefs.diet() == null ? "" : " " + prefs.diet().trim();
            String query = word + " restaurant" + diet;
            context.rememberCuisineSearch(query, word);
            found.add(new SearchIdea(query, SearchPurpose.FOOD_OR_DRINK, typeFor(context, word)));
        }
        return found;
    }

    /** The AI's type for that cuisine, else the general restaurant type; never worked out from the words. */
    private static String typeFor(RecommendationContext context, String cuisine) {
        return context.cuisineTypes().typesOf(cuisine).stream().sorted().findFirst().orElse("restaurant");
    }

    private static void logChoice(SearchSelection.Choice choice) {
        LOG.info("RECOMMENDATIONS wishes: wishes={}, covered={}, left out={}", choice.wishes(), choice.covered(),
                choice.leftOut().stream().map(out -> "\"" + out.idea().query() + "\" (" + out.reason() + ")").toList());
    }

    private List<PlaceCandidate> runTextSearch(RecommendationContext context, PlacesProvider places, Coordinates origin,
            int radiusMeters, SearchIdea idea) {
        String query = idea.query();
        String type = untyped(idea) ? null : idea.placeType();
        context.trail().beginSearch(query);
        context.rememberSearchWishes(query, List.of(idea.purpose()));
        TextSearchTrace.begin((id, primary, types, dropped) -> context.trail().result(query, id, primary, types, dropped));
        List<PlaceCandidate> kept = new ArrayList<>();
        try {
            for (PlaceCandidate place : safely(() -> type == null
                    ? places.searchText(origin, query, radiusMeters, EXTRA_PLACES_PER_SEARCH)
                    : places.searchText(origin, query, radiusMeters, EXTRA_PLACES_PER_SEARCH, type))) {
                context.trail().price(place.id(), place.priceLevel());
                String reason = mismatch(idea, place);
                if (reason == null) {
                    kept.add(place);
                    context.rememberFoundByNotesSearch(place.id(), query);
                    if (searchedForSights(idea)) context.rememberFoundBySightSearch(place.id());
                } else {
                    TextSearchTrace.report(place.id(), place.primaryType(), place.types(), reason);
                }
            }
        } finally {
            TextSearchTrace.end();
        }
        return kept;
    }

    private static boolean searchedForSights(SearchIdea idea) {
        return idea.purpose() == SearchPurpose.SIGHT || idea.purpose() == SearchPurpose.AREA;
    }

    /** A secondary tag never makes a place pass: a sight with a cafe tag is not kept by a food search. */
    private static String mismatch(SearchIdea idea, PlaceCandidate place) {
        SearchPurpose purpose = idea.purpose();
        if (untyped(idea)) return fitsAnArea(place) ? null : "does not match an area search";
        boolean fits = fitsPurpose(purpose, place) || (hasNoHoursOrTicketPurpose(purpose) && AreaTypes.hasNoHoursOrTicket(place));
        return fits ? null : "does not match a " + purpose + " search";
    }

    private static boolean fitsPurpose(SearchPurpose purpose, PlaceCandidate place) {
        if (purpose == SearchPurpose.FOOD_OR_DRINK) return PlaceTypeGroups.isFoodOrDrinkPlace(place);
        return fitsPurposeTypes(purpose, place);
    }

    private static boolean fitsPurposeTypes(SearchPurpose purpose, PlaceCandidate place) {
        String main = place.primaryType();
        if (main != null && !main.isBlank()) return purpose.accepts(main);
        return place.types().stream().anyMatch(purpose::accepts);
    }

    private static boolean hasNoHoursOrTicketPurpose(SearchPurpose purpose) {
        return purpose == SearchPurpose.SIGHT || purpose == SearchPurpose.NATURE;
    }

    private static boolean fitsAnArea(PlaceCandidate place) {
        return AreaTypes.hasNoHoursOrTicket(place) || SearchPurpose.SIGHT.accepts(place.primaryType())
                || SearchPurpose.NATURE.accepts(place.primaryType());
    }

    private static String label(SearchIdea idea) {
        return idea.query() + (idea.purpose() == SearchPurpose.AREA ? " [AREA]" : " [" + idea.purpose() + "/" + idea.placeType() + "]");
    }

    private static boolean untyped(SearchIdea idea) {
        return idea.purpose() == SearchPurpose.AREA
                || idea.purpose() == SearchPurpose.NATURE && SearchPurpose.NO_TYPE.equals(idea.placeType());
    }

    /** A Google outage must not break the normal list. */
    private List<PlaceCandidate> safely(Supplier<List<PlaceCandidate>> search) {
        try {
            return search.get();
        } catch (ProviderUnavailableException unavailable) {
            return List.of();
        }
    }
}
