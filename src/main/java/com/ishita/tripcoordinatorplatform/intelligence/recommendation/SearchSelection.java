package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** No kind crowds out the others; a wish with no AI idea gets our own nearby search, never invented search words. */
final class SearchSelection {
    static final int MAX_SEARCHES = SearchQueries.MOST;

    private SearchSelection() {}

    enum Why { NOT_THIS_CATEGORY, AVOIDED, KIND_ALREADY_SERVED, OVER_TOTAL }

    record LeftOut(SearchIdea idea, Why why, String reason) {
        boolean canStandIn() {
            return why != Why.AVOIDED && why != Why.NOT_THIS_CATEGORY;
        }
    }

    record FillIn(ExplorePreference category, List<SearchPurpose> wishes, List<String> types) {
    }

    record Choice(List<SearchPurpose> wishes, List<SearchIdea> searches, List<FillIn> fillIns, List<LeftOut> leftOut,
            List<String> covered) {}

    static final int MAX_BASE_SEARCHES = 4;

    static List<FillIn> baseSearches(List<SearchPurpose> wishes, Map<SearchPurpose, List<String>> typesByWish) {
        Map<ExplorePreference, Map<List<String>, List<SearchPurpose>>> byCategory = new LinkedHashMap<>();
        for (SearchPurpose wish : wishes)
            byCategory.computeIfAbsent(categoryFor(wish), key -> new LinkedHashMap<>())
                    .computeIfAbsent(typesByWish.getOrDefault(wish, List.of()), key -> new ArrayList<>()).add(wish);
        int total = byCategory.values().stream().mapToInt(Map::size).sum();
        List<FillIn> searches = new ArrayList<>();
        byCategory.forEach((category, groups) -> {
            if (total <= MAX_BASE_SEARCHES) groups.forEach((types, group) -> searches.add(new FillIn(category, List.copyOf(group),
                types)));
            else searches.add(merged(category, groups));
        });
        return searches.stream().limit(MAX_BASE_SEARCHES).toList();
    }

    private static FillIn merged(ExplorePreference category, Map<List<String>, List<SearchPurpose>> groups) {
        List<SearchPurpose> all = groups.values().stream().flatMap(List::stream).toList();
        boolean anyUntyped = groups.containsKey(List.<String>of());
        List<String> types = anyUntyped ? List.of() : groups.keySet().stream().flatMap(List::stream).distinct().toList();
        return new FillIn(category, all, types);
    }

    /** Wishes are served in rounds (each gets its first search, then its second), so no kind gets a third while another has one. */
    static Choice choose(List<SearchIdea> ideas, List<SearchPurpose> wishList, ExplorePreference requested, AvoidedTypes avoid,
            boolean fillInsAllowed, int foodSearches, List<SearchPurpose> ticked) {
        List<LeftOut> leftOut = new ArrayList<>();
        List<SearchIdea> inCategory = new ArrayList<>();
        for (SearchIdea idea : ideas) {
            if (fitsCategory(requested, idea)) inCategory.add(idea);
            else leftOut.add(new LeftOut(idea, Why.NOT_THIS_CATEGORY, "not this category"));
        }
        List<SearchPurpose> wishes = withTickedFirst(ticked, wishesFor(wishList, requested));
        List<SearchIdea> usable = new ArrayList<>();
        for (SearchIdea idea : inCategory) {
            if (isAvoided(idea, avoid)) leftOut.add(new LeftOut(idea, Why.AVOIDED, "avoided"));
            else usable.add(idea);
        }
        return new Picker(usable, wishes, fillInsAllowed, foodSearches).pick(leftOut);
    }

    static List<SearchPurpose> tickedWishes(List<String> interests, List<SearchPurpose> aiWishes, ExplorePreference requested) {
        if (requested != ExplorePreference.ANYTHING) return List.of();
        List<SearchPurpose> ticked = new ArrayList<>();
        for (String interest : interests == null ? List.<String>of() : interests) {
            ExplorePreference category = InterestSearchMap.searchFor(interest);
            if (category == null) continue;
            SearchPurpose wish = coveringWish(category, aiWishes);
            if (wish != null && !ticked.contains(wish)) ticked.add(wish);
        }
        return ticked;
    }

    static List<FillIn> tickedSearches(List<String> interests, List<SearchPurpose> aiWishes, ExplorePreference requested) {
        if (requested != ExplorePreference.ANYTHING) return List.of();
        Map<ExplorePreference, List<String>> types = new LinkedHashMap<>();
        Map<ExplorePreference, SearchPurpose> wish = new LinkedHashMap<>();
        for (String interest : interests == null ? List.<String>of() : interests) {
            ExplorePreference category = InterestSearchMap.searchFor(interest);
            if (category == null) continue;
            var list = types.computeIfAbsent(category, key -> new ArrayList<>());
            InterestSearchMap.typesFor(interest).stream().filter(type -> !list.contains(type)).forEach(list::add);
            wish.putIfAbsent(category, coveringWish(category, aiWishes));
        }
        List<FillIn> searches = new ArrayList<>();
        types.forEach((category, list) -> searches.add(new FillIn(category, List.of(wish.get(category)), List.copyOf(list))));
        return searches;
    }

    static List<FillIn> baseSearches(List<SearchPurpose> wishes, Map<SearchPurpose, List<String>> typesByWish, List<FillIn> ticked) {
        List<FillIn> searches = new ArrayList<>(ticked);
        for (FillIn other : baseSearches(wishes, typesByWish))
            if (ticked.stream().noneMatch(search -> search.category() == other.category())) searches.add(other);
        return searches.stream().limit(MAX_BASE_SEARCHES).toList();
    }

    private static SearchPurpose coveringWish(ExplorePreference category, List<SearchPurpose> aiWishes) {
        for (SearchPurpose wish : aiWishes == null ? List.<SearchPurpose>of() : aiWishes)
            if (purposeFits(category, wish)) return wish;
        for (SearchPurpose purpose : SearchPurpose.values())
            if (purposeFits(category, purpose)) return purpose;
        return null;
    }

    private static List<SearchPurpose> withTickedFirst(List<SearchPurpose> ticked, List<SearchPurpose> wishes) {
        LinkedHashSet<SearchPurpose> all = new LinkedHashSet<>(ticked);
        all.addAll(wishes);
        return List.copyOf(all);
    }

    static ExplorePreference categoryFor(SearchPurpose purpose) {
        return switch (purpose) {
            case AREA, SIGHT -> ExplorePreference.SIGHTSEEING;
            case NATURE -> ExplorePreference.OUTDOORS;
            case ENTERTAINMENT, ACTIVITY -> ExplorePreference.ENTERTAINMENT;
            case FOOD_OR_DRINK -> ExplorePreference.FOOD;
            case SHOPPING -> ExplorePreference.SHOPPING;
        };
    }

    private static List<SearchPurpose> wishesFor(List<SearchPurpose> wishList, ExplorePreference requested) {
        return new LinkedHashSet<>(wishList).stream().filter(wish -> purposeFits(requested, wish)).toList();
    }

    private static boolean purposeFits(ExplorePreference requested, SearchPurpose purpose) {
        return switch (requested) {
            case ANYTHING -> true;
            case SIGHTSEEING -> purpose == SearchPurpose.SIGHT || purpose == SearchPurpose.AREA;
            case CULTURE -> purpose == SearchPurpose.SIGHT;
            case FOOD -> purpose == SearchPurpose.FOOD_OR_DRINK;
            case SHOPPING -> purpose == SearchPurpose.SHOPPING;
            case OUTDOORS, RELAXATION -> purpose == SearchPurpose.NATURE;
            case ENTERTAINMENT -> purpose == SearchPurpose.ENTERTAINMENT || purpose == SearchPurpose.ACTIVITY;
        };
    }

    private static boolean fitsCategory(ExplorePreference requested, SearchIdea idea) {
        if (purposeFits(requested, idea.purpose())) return true;
        return requested == ExplorePreference.RELAXATION && idea.purpose() == SearchPurpose.ACTIVITY
                && "spa".equals(idea.placeType());
    }

    private static boolean isAvoided(SearchIdea idea, AvoidedTypes avoid) {
        return avoid != null && avoid.matches(idea.placeType());
    }

    private static final class Picker {
        private final List<SearchIdea> usable;
        private final List<SearchPurpose> wishes;
        private final boolean fillInsAllowed;
        private final List<SearchIdea> searches = new ArrayList<>();
        private final Map<ExplorePreference, List<SearchPurpose>> fillIns = new LinkedHashMap<>();

        private final int foodSearches;

        Picker(List<SearchIdea> usable, List<SearchPurpose> wishes, boolean fillInsAllowed, int foodSearches) {
            this.foodSearches = foodSearches;
            this.usable = usable;
            this.wishes = wishes;
            this.fillInsAllowed = fillInsAllowed;
        }

        Choice pick(List<LeftOut> leftOut) {
            for (int round = 1; round <= MAX_SEARCHES; round++) {
                for (SearchPurpose wish : wishes) {
                    if (searchesFor(wish) < round) addOneFor(wish, round);
                }
                if (round == 1) giveEveryWishItsFirstSearch();
            }
            for (SearchIdea idea : usable) {
                if (!wishes.contains(idea.purpose()) && slotsUsed() < MAX_SEARCHES) searches.add(idea);
            }
            for (SearchIdea idea : usable) {
                if (!searches.contains(idea)) leftOut.add(leftOutAfterPicking(idea));
            }
            return new Choice(wishes, List.copyOf(searches), fillInList(), List.copyOf(leftOut), coveredLines());
        }

        /** Cuisine searches look for the traveller's cuisines, not a wish, so a wish with no search of its own gets its first one here. */
        private void giveEveryWishItsFirstSearch() {
            for (SearchPurpose wish : wishes) {
                if (ownSearchesFor(wish) == 0) addOneFor(wish, 1);
            }
        }

        private void addOneFor(SearchPurpose wish, int round) {
            var next = usable.stream().filter(idea -> idea.purpose() == wish && !searches.contains(idea)).findFirst();
            if (next.isPresent() && slotsUsed() < MAX_SEARCHES) {
                searches.add(next.get());
            } else if (next.isEmpty() && fillInsAllowed && !hasFillIn(wish) && (round == 1 || otherWishHasMore(wish, round))) {
                ExplorePreference category = categoryFor(wish);
                if (fillIns.containsKey(category) || slotsUsed() < MAX_SEARCHES) {
                    fillIns.computeIfAbsent(category, key -> new ArrayList<>()).add(wish);
                }
            }
        }

        private boolean otherWishHasMore(SearchPurpose wish, int round) {
            for (SearchPurpose other : wishes) {
                long unused = usable.stream().filter(idea -> idea.purpose() == other && !searches.contains(idea)).count();
                if (other != wish && unused > Math.max(0, round - searchesFor(other))) return true;
            }
            return false;
        }

        private int slotsUsed() { return searches.size() + fillIns.size(); }

        private boolean hasFillIn(SearchPurpose wish) {
            return fillIns.get(categoryFor(wish)) != null && fillIns.get(categoryFor(wish)).contains(wish);
        }

        private int ownSearchesFor(SearchPurpose wish) {
            return (int) searches.stream().filter(idea -> idea.purpose() == wish).count() + (hasFillIn(wish) ? 1 : 0);
        }

        private int searchesFor(SearchPurpose wish) {
            int own = wish == SearchPurpose.FOOD_OR_DRINK ? foodSearches : 0;
            return own + (int) searches.stream().filter(idea -> idea.purpose() == wish).count() + (hasFillIn(wish) ? 1 : 0);
        }

        private LeftOut leftOutAfterPicking(SearchIdea idea) {
            int has = searchesFor(idea.purpose());
            return wishes.contains(idea.purpose()) && has >= 2
                    ? new LeftOut(idea, Why.KIND_ALREADY_SERVED, "its kind already has " + has)
                    : new LeftOut(idea, Why.OVER_TOTAL, "over the total of " + MAX_SEARCHES + " searches");
        }

        private List<FillIn> fillInList() {
            return fillIns.entrySet().stream().map(entry -> new FillIn(entry.getKey(), List.copyOf(entry.getValue()), List.of())).toList();
        }

        private List<String> coveredLines() {
            List<String> lines = new ArrayList<>();
            for (SearchPurpose wish : wishes) {
                List<String> parts = new ArrayList<>();
                searches.stream().filter(idea -> idea.purpose() == wish).forEach(idea -> parts.add("\"" + idea.query() + "\""));
                if (hasFillIn(wish)) parts.add(fillInText(wish));
                if (wish == SearchPurpose.FOOD_OR_DRINK && foodSearches > 0) parts.add(foodSearches + " cuisine searches");
                lines.add(wish + ": " + (parts.isEmpty() ? "not covered" : String.join(", ", parts)));
            }
            return lines;
        }

        private String fillInText(SearchPurpose wish) {
            ExplorePreference category = categoryFor(wish);
            List<SearchPurpose> sharers = fillIns.get(category);
            return "fill-in nearby " + category + (sharers.size() > 1 ? " (shared by " + sharers + ")" : "");
        }
    }
}
