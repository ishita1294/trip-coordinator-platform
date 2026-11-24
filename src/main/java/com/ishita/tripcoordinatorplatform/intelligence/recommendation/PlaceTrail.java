package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import java.time.Instant;

/** Diagnostic only: IDs and Google type names, never names or addresses. Logged once per search, never stored. */
public final class PlaceTrail {
    private record Result(String id, String primaryType, List<String> types) {}

    private final Map<String, List<Result>> searches = new LinkedHashMap<>();
    private final Map<String, String> fates = new LinkedHashMap<>();
    private final Map<String, Cause> causes = new LinkedHashMap<>();
    private final Set<String> keptIds = new HashSet<>();

    public enum Cause { OTHER, EVALUATION_UNASSESSED, POOL_CUT }
    private final Map<String, String> nearbyKinds = new LinkedHashMap<>();

    private final Map<String, String> prices = new LinkedHashMap<>();

    private String window = "none";
    private List<String> tickedInterests = List.of();

    public void searchContext(Instant start, Instant end, List<String> interests) {
        window = (start == null ? "unknown" : start.toString()) + "–" + (end == null ? "open" : end.toString());
        tickedInterests = interests == null ? List.of() : List.copyOf(interests);
    }

    public void price(String id, String priceLevel) {
        if (id != null && priceLevel != null) prices.put(id, priceLevel);
    }

    String priceOf(String id) {
        return switch (prices.getOrDefault(id, "")) {
            case "PRICE_LEVEL_FREE" -> "FREE";
            case "PRICE_LEVEL_INEXPENSIVE" -> "$";
            case "PRICE_LEVEL_MODERATE" -> "$$";
            case "PRICE_LEVEL_EXPENSIVE" -> "$$$";
            case "PRICE_LEVEL_VERY_EXPENSIVE" -> "$$$$";
            default -> "none";
        };
    }

    public void beginSearch(String query) {
        searches.computeIfAbsent(query, q -> new ArrayList<>());
    }

    public void beginNearby(String key, String kind) {
        beginSearch(key);
        nearbyKinds.put(key, kind);
    }

    public void result(String query, String id, String primaryType, List<String> types, String droppedAtProvider) {
        var seen = searches.computeIfAbsent(query, q -> new ArrayList<>());
        if (seen.stream().noneMatch(result -> result.id().equals(id)))
            seen.add(new Result(id, primaryType, types == null ? List.of() : types));
        if (droppedAtProvider != null) drop(id, droppedAtProvider);
    }

    public void drop(String id, String where) {
        drop(id, Cause.OTHER, where);
    }

    public void drop(String id, Cause cause, String where) {
        if (id != null && fates.putIfAbsent(id, "dropped: " + where) == null) causes.put(id, cause);
    }

    public void reached(String id, String where) {
        if (id != null && fates.putIfAbsent(id, where) == null) keptIds.add(id);
    }

    public void shown(String id) {
        if (id != null && (!fates.containsKey(id) || keptIds.contains(id))) fates.put(id, "kept (shown)");
    }

    boolean leftUnchecked(String query) {
        return searches.getOrDefault(query, List.of()).stream().anyMatch(result -> {
            Cause cause = causes.get(result.id());
            return !fates.containsKey(result.id()) || cause == Cause.EVALUATION_UNASSESSED || cause == Cause.POOL_CUT;
        });
    }

    String fateOf(String id) {
        return fates.getOrDefault(id, "not evaluated (deferred or over budget)");
    }

    public void log(Logger log) {
        searches.forEach((query, results) -> {
            var each = new ArrayList<String>();
            for (Result r : results) each.add(r.id() + "|" + r.primaryType() + "|" + String.join(",", r.types()) + "|" + fateOf(r.id())
                + "|price " + priceOf(r.id()));
            String kind = nearbyKinds.get(query);
            if (kind != null) log.info("RECOMMENDATIONS nearby search: kind={} results={} window={} ticked={} [{}]", kind, results.size(),
                window, tickedInterests, String.join("; ", each));
            else log.info("RECOMMENDATIONS text search: query=\"{}\" results={} window={} ticked={} [{}]", query, results.size(),
                window, tickedInterests, String.join("; ", each));
        });
    }

    public boolean isEmpty() {
        return searches.isEmpty();
    }
}
