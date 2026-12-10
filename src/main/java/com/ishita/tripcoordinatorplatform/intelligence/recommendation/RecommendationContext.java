package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;

import java.util.Set;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** State for one request only; hidden and planned places stay out even with preferences off. */
public final class RecommendationContext {
    private final TravellerPreferences preferences;
    private final Set<String> hiddenPlaceIds;
    private final Set<String> plannedPlaceIds;
    private final boolean preferencesUsed;
    private int removedByPreferences;
    private String searchSource = "none";

    public RecommendationContext(TravellerPreferences preferences, Set<String> hiddenPlaceIds, Set<String> plannedPlaceIds,
            boolean preferencesUsed) {
        this.preferences = preferences == null ? TravellerPreferences.empty() : preferences;
        this.hiddenPlaceIds = hiddenPlaceIds == null ? Set.of() : hiddenPlaceIds;
        this.plannedPlaceIds = plannedPlaceIds == null ? Set.of() : plannedPlaceIds;
        this.preferencesUsed = preferencesUsed;
    }

    public static RecommendationContext none() {
        return new RecommendationContext(TravellerPreferences.empty(), Set.of(), Set.of(), false);
    }

    private final PlaceTrail trail = new PlaceTrail();

    private String area;

    public void rememberArea(String areaDescription) { area = areaDescription; }

    public String area() { return area; }

    private String startName;

    public void rememberStartName(String name) { startName = name; }

    public String startName() { return startName; }

    private String startPlaceId;

    public void rememberStartPlaceId(String id) { startPlaceId = id; }

    public String startPlaceId() { return startPlaceId; }

    private String startNeighbourhood;

    public void rememberStartNeighbourhood(String name) { startNeighbourhood = name; }

    public String startNeighbourhood() { return startNeighbourhood; }

    public PlaceTrail trail() { return trail; }

    public TravellerPreferences preferences() { return preferences; }

    public Set<String> hiddenPlaceIds() { return hiddenPlaceIds; }

    public Set<String> plannedPlaceIds() { return plannedPlaceIds; }

    public boolean preferencesUsed() { return preferencesUsed; }

    public int removedByPreferences() { return removedByPreferences; }

    void countRemovedByPreferences() { removedByPreferences++; }

    public String searchSource() { return searchSource; }

    void useSearchSource(String source) { searchSource = source; }

    private final Map<String, List<String>> foundByNotesSearch = new HashMap<>();
    private CuisineTypes cuisineTypes = CuisineTypes.NONE;

    void rememberCuisineTypes(CuisineTypes read) { cuisineTypes = read == null ? CuisineTypes.NONE : read; }

    public CuisineTypes cuisineTypes() { return cuisineTypes; }

    void rememberFoundByNotesSearch(String placeId, String query) {
        var queries = foundByNotesSearch.computeIfAbsent(placeId, id -> new ArrayList<>());
        if (!queries.contains(query)) queries.add(query);
    }

    public String foundByNotesSearch(String placeId) {
        var queries = foundByNotesSearch.get(placeId);
        return queries == null ? null : queries.getFirst();
    }

    private final Map<String, String> cuisineSearches = new LinkedHashMap<>();

    void rememberCuisineSearch(String search, String cuisine) { cuisineSearches.put(search, cuisine); }

    Map<String, String> cuisineSearches() { return Map.copyOf(cuisineSearches); }

    private List<SearchPurpose> wishes = List.of();
    private final Map<String, List<SearchPurpose>> wishesOfSearch = new LinkedHashMap<>();

    void rememberWishes(List<SearchPurpose> wishList) { wishes = List.copyOf(wishList); }

    public List<SearchPurpose> wishes() { return wishes; }

    void rememberSearchWishes(String search, List<SearchPurpose> forWishes) {
        wishesOfSearch.put(search, List.copyOf(forWishes));
    }

    private final List<String> tickedSearches = new ArrayList<>();
    private final Map<String, Set<String>> tickedTypes = new HashMap<>();

    void rememberTickedSearch(String search, List<String> interestTypes) {
        tickedSearches.add(search);
        tickedTypes.put(search, Set.copyOf(interestTypes));
    }

    Set<String> tickedTypesOf(String search) { return tickedTypes.getOrDefault(search, Set.of()); }

    List<String> tickedSearches() { return List.copyOf(tickedSearches); }

    List<String> searchesOf(SearchPurpose wish) {
        return wishesOfSearch.entrySet().stream().filter(entry -> entry.getValue().contains(wish))
                .map(Map.Entry::getKey).filter(search -> !tickedSearches.contains(search)).toList();
    }

    boolean foundByTicked(String placeId) {
        return notesSearchesFor(placeId).stream().anyMatch(tickedSearches::contains);
    }

    List<SearchPurpose> wishesOf(String placeId) {
        var found = notesSearchesFor(placeId).stream().flatMap(search -> wishesOfSearch.getOrDefault(search, List.of()).stream())
                .collect(Collectors.toSet());
        return wishes.stream().filter(found::contains).toList();
    }

    private final List<String> cutOff = new ArrayList<>();

    /** Kept only for this search, so "Explore more places" can offer them next. */
    void rememberCutOff(List<String> placeIds) { cutOff.addAll(placeIds); }

    public List<String> cutOff() { return List.copyOf(cutOff); }

    private final Set<String> foundBySightSearch = new HashSet<>();

    void rememberFoundBySightSearch(String placeId) { foundBySightSearch.add(placeId); }

    public boolean searchedForSights(String placeId) {
        return foundBySightSearch.contains(placeId);
    }

    public Map<String, SearchPurpose> foundForPurposes() {
        Map<String, SearchPurpose> purposes = new HashMap<>();
        foundByNotesSearch.forEach((id, searches) -> searches.stream()
                .map(search -> wishesOfSearch.getOrDefault(search, List.of())).filter(list -> !list.isEmpty())
                .findFirst().ifPresent(list -> purposes.put(id, list.getFirst())));
        // A place any nightlife search found counts as found for it.
        foundByNotesSearch.forEach((id, searches) -> {
            if (searches.stream().anyMatch(search -> wishesOfSearch.getOrDefault(search, List.of())
                    .contains(SearchPurpose.ENTERTAINMENT))) purposes.put(id, SearchPurpose.ENTERTAINMENT);
        });
        return Map.copyOf(purposes);
    }

    private boolean notesNotUsed;

    void rememberNotesNotUsed() { notesNotUsed = true; }

    public boolean notesNotUsed() { return notesNotUsed; }

    private final Map<String, PlaceCandidate> avoidedPlaces = new LinkedHashMap<>();
    private final Map<String, BeyondLimit> beyondLimit = new LinkedHashMap<>();

    public record BeyondLimit(PlaceCandidate place, RouteEstimate route) {}

    void rememberAvoidedPlace(PlaceCandidate place) { avoidedPlaces.putIfAbsent(place.id(), place); }

    public List<PlaceCandidate> avoidedPlaces() { return List.copyOf(avoidedPlaces.values()); }

    public void rememberBeyondLimit(PlaceCandidate place, RouteEstimate route) {
        beyondLimit.putIfAbsent(place.id(), new BeyondLimit(place, route));
    }

    public List<BeyondLimit> beyondLimit() { return List.copyOf(beyondLimit.values()); }

    private AvoidedTypes avoidedTypes = AvoidedTypes.NONE;
    private boolean avoidNotApplied;
    private boolean avoidRead;

    void rememberAvoided(AvoidedTypes read, List<String> avoidText) {
        if (avoidText == null || avoidText.isEmpty()) return;
        if (read == null) avoidNotApplied = true;
        else {
            avoidedTypes = read;
            avoidRead = true;
        }
    }

    /** False too when the search never got as far as reading the avoid list. */
    public boolean avoidFullyApplied() { return avoidRead && !avoidedTypes.partlyUnmatched(); }

    public AvoidedTypes avoidedTypes() { return avoidedTypes; }

    public boolean avoidNotApplied() { return avoidNotApplied; }

    public List<String> notesSearchesFor(String placeId) {
        return List.copyOf(foundByNotesSearch.getOrDefault(placeId, List.of()));
    }

    public Map<String, String> foundByNotesSearches() {
        Map<String, String> best = new HashMap<>();
        foundByNotesSearch.keySet().forEach(id -> best.put(id, foundByNotesSearch(id)));
        return Map.copyOf(best);
    }
}
