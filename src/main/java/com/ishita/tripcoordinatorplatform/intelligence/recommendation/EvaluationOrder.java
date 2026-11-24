package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Profile("!document-worker")
@Service
public class EvaluationOrder {
    /** The screen shows only a few places of one kind, so this decides whose cuisine is shown. */
    public <T> List<T> cuisineFoodFirst(RecommendationContext context, List<T> ranked,
            Function<T, PlaceCandidate> placeOf) {
        Predicate<T> food = item -> PlaceTypeGroups
                .isFoodOrDrinkPlace(placeOf.apply(item));
        Predicate<T> fromCuisine = item -> context.notesSearchesFor(placeOf.apply(item).id()).stream()
                .anyMatch(search -> context.cuisineSearches().containsKey(search));
        var foodOrdered = new ArrayList<>(ranked.stream().filter(food.and(fromCuisine)).toList());
        foodOrdered.addAll(ranked.stream().filter(food.and(fromCuisine.negate())).toList());
        var next = foodOrdered.iterator();
        List<T> result = new ArrayList<>();
        for (T item : ranked) result.add(food.test(item) ? next.next() : item);
        return result;
    }

    public List<String> notesFirst(RecommendationContext context, List<String> ids) {
        var queries = cuisinesFirst(context, ids, Set.of());
        return withTheRest(roundRobin(queries.values()), ids);
    }

    public List<String> wishRoundRobin(RecommendationContext context, List<String> ids) {
        return roundRobinOfWishes(context, ids, Set.copyOf(context.wishes()),
                Set.copyOf(context.tickedSearches()));
    }

    private List<String> roundRobinOfWishes(RecommendationContext context, List<String> ids, Set<SearchPurpose> only,
            Set<String> onlyTicked) {
        if (context.wishes().isEmpty()) return notesFirst(context, ids);
        var queues = new ArrayList<ArrayDeque<String>>();
        for (String search : context.tickedSearches())
            if (onlyTicked.contains(search)) queues.add(new ArrayDeque<>(idsOfSearches(context, ids, List.of(search))));
        for (SearchPurpose wish : context.wishes())
            if (only.contains(wish)) queues.add(new ArrayDeque<>(idsOfSearches(context, ids, context.searchesOf(wish))));
        return withTheRest(roundRobin(queues), ids);
    }

    /** Takes one id from each queue in turn, skipping ids already taken, until every queue is empty. */
    private static Set<String> roundRobin(Collection<ArrayDeque<String>> queues) {
        var taken = new LinkedHashSet<String>();
        for (boolean more = true; more;) {
            more = false;
            for (var queue : queues) {
                while (!queue.isEmpty() && taken.contains(queue.peek())) queue.poll();
                if (!queue.isEmpty()) {
                    taken.add(queue.poll());
                    more = true;
                }
            }
        }
        return taken;
    }

    private static List<String> withTheRest(Set<String> first, List<String> ids) {
        var result = new ArrayList<>(first);
        ids.stream().filter(id -> !first.contains(id)).forEach(result::add);
        return result;
    }

    private static List<String> idsOfSearches(RecommendationContext context, List<String> ids, List<String> shareSearches) {
        var searches = new ArrayList<>(shareSearches);
        searches.sort(Comparator.comparing(search -> !context.cuisineSearches().containsKey(search)));
        var queues = searches.stream().map(search -> new ArrayDeque<>(
                ids.stream().filter(id -> context.notesSearchesFor(id).contains(search)).toList())).toList();
        return List.copyOf(roundRobin(queues));
    }

    private static Set<SearchPurpose> wishesWithoutFit(RecommendationContext context, List<PlaceCandidate> fitting) {
        var missing = new LinkedHashSet<>(context.wishes());
        fitting.forEach(p -> missing.removeAll(context.wishesOf(p.id())));
        return missing;
    }

    private static Set<String> tickedWithoutFit(RecommendationContext context, List<PlaceCandidate> fitting) {
        var missing = new LinkedHashSet<>(context.tickedSearches());
        fitting.forEach(p -> missing.removeIf(search -> context.notesSearchesFor(p.id()).contains(search)));
        return missing;
    }

    private static Map<String, ArrayDeque<String>> cuisinesFirst(RecommendationContext context, List<String> ids,
            Set<String> skip) {
        var all = new LinkedHashMap<String, ArrayDeque<String>>();
        for (String id : ids)
            for (String query : context.notesSearchesFor(id))
                if (!skip.contains(query)) all.computeIfAbsent(query, q -> new ArrayDeque<>()).add(id);
        var ordered = new LinkedHashMap<String, ArrayDeque<String>>();
        all.entrySet().stream().filter(e -> context.cuisineSearches().containsKey(e.getKey()))
                .forEach(e -> ordered.put(e.getKey(), e.getValue()));
        all.forEach(ordered::putIfAbsent);
        return ordered;
    }

    public List<String> waitingFirst(RecommendationContext context, List<PlaceCandidate> fitting, List<String> remainingIds) {
        if (!context.wishes().isEmpty())
            return roundRobinOfWishes(context, remainingIds, wishesWithoutFit(context, fitting), tickedWithoutFit(context, fitting));
        var covered = new HashSet<String>();
        fitting.forEach(p -> covered.addAll(context.notesSearchesFor(p.id())));
        var queues = cuisinesFirst(context, remainingIds, covered);
        return withTheRest(roundRobin(queues.values()), remainingIds);
    }

    public boolean notesSearchWaiting(RecommendationContext context, List<PlaceCandidate> fitting, List<String> remainingIds) {
        if (!context.wishes().isEmpty()) {
            var missing = wishesWithoutFit(context, fitting);
            var missingTicked = tickedWithoutFit(context, fitting);
            return remainingIds.stream().anyMatch(id -> context.wishesOf(id).stream().anyMatch(missing::contains)
                    || context.notesSearchesFor(id).stream().anyMatch(missingTicked::contains));
        }
        var covered = new HashSet<String>();
        fitting.forEach(p -> covered.addAll(context.notesSearchesFor(p.id())));
        for (String id : remainingIds)
            for (String query : context.notesSearchesFor(id)) if (!covered.contains(query)) return true;
        return false;
    }
}
