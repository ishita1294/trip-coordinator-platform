package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreAttribution;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExplorePlace;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreStatus;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreRequest;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreResponse;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationFilters;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationNotes;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

public final class AssistantExplore {
    public static final int MAX_PLACES = 10;
    private static final int MAX_WARNINGS = 10;
    private static final int MAX_WARNING_LENGTH = 300;
    // The Explore tab's usual visit lengths (USUAL_VISIT_MINUTES in frontend/src/components/ExploreActivityPlan.jsx).
    private static final Map<String, Integer> USUAL_VISIT_MINUTES = Map.ofEntries(Map.entry("restaurant", 60), Map.entry("cafe", 45),
            Map.entry("coffee_shop", 30), Map.entry("bakery", 20), Map.entry("museum", 90), Map.entry("art_gallery", 60),
            Map.entry("park", 60), Map.entry("hindu_temple", 45), Map.entry("shopping_mall", 90), Map.entry("market", 60),
            Map.entry("tourist_attraction", 75));
    private static final int DEFAULT_VISIT_MINUTES = 60;

    private static final Set<String> USABLE_STAGES = Set.of("SUITABLE", "VERIFY_DETAILS", "FEASIBLE", "CONDITIONAL");
    private static final Pattern REASON_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,60}");

    private AssistantExplore() {}

    public static Optional<ExploreRequest> request(Long actorId, FreeTimeOpportunities.Opportunity window, String scheduleRevision,
            TravellerPreferences preferences, Instant now, ExploreRequest.StartContext startContext, Reservation hotel,
            String startPlaceId) {
        // A start the traveller named replaces whatever the itinerary would give.
        Coordinates start = null;
        String placeId = startPlaceId;
        if (placeId == null) {
            start = startPoint(window);
            if (start == null)
                placeId = addedPlaceId(window);
        }
        if (start == null && placeId == null && hotel != null) {
            var saved = hotel.getStructuredLocation();
            if (saved != null && saved.getLatitude() != null && saved.getLongitude() != null)
                start = new Coordinates(saved.getLatitude().doubleValue(), saved.getLongitude().doubleValue());
            placeId = start == null && PlaceIds.isValid(hotel.getMeetingPlaceId()) ? hotel.getMeetingPlaceId() : null;
        }
        if (start == null && placeId == null)
            return Optional.empty();
        var location = start == null ? null : new LocationObservation(start, LocationObservation.Source.SELECTED, now, null);
        var selection = new FreeTimeOpportunities.Selection(window.id(), scheduleRevision, null, null);
        return Optional.of(new ExploreRequest(actorId, location, travelMode(preferences), null, null, null, null, null, null, null,
                selection, null, ExploreRequest.Workflow.AUTO, null, startContext, null, null, placeId));
    }

    // A place added from Explore keeps only its ID, so Explore looks the start up from it, as the Explore tab does.
    private static String addedPlaceId(FreeTimeOpportunities.Opportunity window) {
        var before = window.before();
        if (before == null || before.flight() || before.endingEvidence() == null)
            return null;
        var end = before.endingEvidence();
        return end.confirmed() && PlaceIds.isValid(end.placeId()) ? end.placeId() : null;
    }

    private static Coordinates startPoint(FreeTimeOpportunities.Opportunity window) {
        if (window.suggestedOrigin() != null)
            return window.suggestedOrigin();
        if (window.before() != null && !window.before().flight())
            return window.before().coordinates();
        return null;
    }

    static TravelMode travelMode(TravellerPreferences preferences) {
        if (preferences.travelModes() == null)
            return TravelMode.WALK;
        for (String saved : preferences.travelModes()) {
            var modes = RecommendationFilters.allowedModes(List.of(saved));
            if (!modes.isEmpty())
                return modes.iterator().next();
        }
        return TravelMode.WALK;
    }

    public static ExploreWindow window(FreeTimeOpportunities.Opportunity window) {
        return new ExploreWindow(window.id(), window.localDate(), window.timeZone(), window.localEarliestStart(),
                window.localLatestEnd(), window.calendarMinutes());
    }

    // `dropped` gets a count for each reason a returned visit was left out, for the search's log line.
    public static ExploreOutcome result(ExploreResponse response, ExploreWindow window, String startPlaceId,
            Map<String, Integer> dropped, boolean startedFromHotel) {
        var visits = new ArrayList<>(response.feasible());
        visits.addAll(response.conditional());
        var places = new ArrayList<ExplorePlace>();
        var cards = new ArrayList<ExploreCard>();
        for (var visit : visits) {
            var place = visit.place();
            if (places.size() == MAX_PLACES) {
                dropped.merge("over_cap", 1, Integer::sum);
                continue;
            }
            if (!PlaceIds.isValid(place.id())) {
                dropped.merge("bad_id", 1, Integer::sum);
                continue;
            }
            // The card shows the times Plan this will check, and a place that check would refuse is not suggested.
            var times = usualLength(place, ExplorePlanService.planTimes(place, visit.visitStartsAt(), visit.visitEndsAt()));
            if (times.isEmpty()) {
                dropped.merge("no_valid_visit", 1, Integer::sum);
                continue;
            }
            var opening = openingAt(place, times.get().startsAt());
            boolean usual = false;
            Instant opensAt = null;
            Instant closesAt = null;
            if (opening != null) {
                opensAt = opening.opensAt();
                closesAt = opening.closesAt();
                usual = place.hours().kindFor(times.get().endsAt()) == PlaceCandidate.HoursKind.USUAL;
            }
            Long travel = minutes(visit.outbound());
            var shown = new ExplorePlace(place.id(), whyItFits(place, response.recommendation()), visit.status(), travel,
                    times.get().startsAt(), times.get().endsAt(), opensAt, closesAt, usual);
            places.add(shown);
            cards.add(new ExploreCard(shown, place.name(), place.address(), place.mapsUri(), attributions(place, visit.outbound())));
        }
        var status = ExploreStatus.FOUND;
        if (places.isEmpty())
            status = response.searchCutShort() ? ExploreStatus.SEARCH_UNFINISHED : ExploreStatus.NOTHING_FITS;
        return new ExploreOutcome(status, window.id(), window.timeZone(), List.of(), places, warnings(response, cards), cards,
                leftOut(response), startedFromHotel, startPlaceId, window);
    }

    // A long window is not filled: the visit is cut to the usual length when the place is still open for all of it.
    private static Optional<ExplorePlanService.PlanTimes> usualLength(PlaceCandidate place, Optional<ExplorePlanService.PlanTimes> fits) {
        if (fits.isEmpty())
            return fits;
        var start = fits.get().startsAt();
        int usual = USUAL_VISIT_MINUTES.getOrDefault(place.primaryType(), DEFAULT_VISIT_MINUTES);
        var end = start.plusSeconds(usual * 60L);
        if (!end.isBefore(fits.get().endsAt()))
            return fits;
        return ExplorePlanService.planTimes(place, start, end).or(() -> fits);
    }

    // Explore's sentences may name places, so the fit text uses only the matched interests and the kind of place.
    private static String whyItFits(PlaceCandidate place, RecommendationNotes notes) {
        var interests = notes.placeFits().get(place.id()).matchedInterests();
        if (interests.isEmpty())
            return kindFit(place, notes);
        var kind = kindOf(place, notes);
        return "matches your interests: " + String.join(", ", interests) + (kind == null ? "" : "; " + kind);
    }

    // For a group search, where the matched interests could point at one traveller.
    public static String kindFit(PlaceCandidate place, RecommendationNotes notes) {
        var kind = kindOf(place, notes);
        return kind == null ? "fits the free time" : kind;
    }

    private static String kindOf(PlaceCandidate place, RecommendationNotes notes) {
        var group = notes.placeFits().get(place.id()).kindGroup();
        return group == null || group.isBlank() ? null : "kind: " + group;
    }

    private static PlaceCandidate.OpeningInterval openingAt(PlaceCandidate place, Instant at) {
        if (at == null || place.hours() == null)
            return null;
        for (var interval : place.hours().intervals()) {
            if (!at.isBefore(interval.opensAt()) && at.isBefore(interval.closesAt()))
                return interval;
        }
        return null;
    }

    private static Long minutes(RouteEstimate route) {
        if (route == null)
            return null;
        return (Duration.between(route.departureAt(), route.arrivalAt()).toSeconds() + 59) / 60;
    }

    private static List<ExploreAttribution> attributions(PlaceCandidate place, RouteEstimate route) {
        var all = new ArrayList<ExploreAttribution>();
        place.attributions().forEach(a -> all.add(new ExploreAttribution(a.name(), a.uri())));
        if (route != null)
            route.attributions().forEach(a -> all.add(new ExploreAttribution(a.name(), a.uri())));
        return all;
    }

    // Counts only, by reason code, so the model can say why few places fit without any place name.
    private static Map<String, Integer> leftOut(ExploreResponse response) {
        var counts = new TreeMap<String, Integer>();
        var found = response.discovery();
        if (found != null) {
            for (var decision : found.decisions()) {
                if (USABLE_STAGES.contains(decision.stage()))
                    continue;
                decision.reasons().stream().filter(reason -> REASON_CODE.matcher(reason).matches() && !reason.startsWith("PROVIDER_ACTIVITY_EVIDENCE"))
                        .forEach(reason -> counts.merge(reason, 1, Integer::sum));
            }
        }
        var notes = response.recommendation();
        if (notes != null) {
            if (!notes.hiddenByAvoid().isEmpty())
                counts.put("HIDDEN_BY_AVOID", notes.hiddenByAvoid().size());
            if (notes.beyondLimit() != null && !notes.beyondLimit().places().isEmpty())
                counts.put("BEYOND_LIMIT", notes.beyondLimit().places().size());
            if (notes.removedByPreferences() > 0)
                counts.put("REMOVED_BY_PREFERENCES", notes.removedByPreferences());
        }
        return counts;
    }

    // Warnings can contain Google place names, so any that mention a card's name are dropped.
    private static List<String> warnings(ExploreResponse response, List<ExploreCard> cards) {
        var kept = new ArrayList<String>();
        for (String warning : response.warnings()) {
            if (kept.size() == MAX_WARNINGS)
                break;
            if (mentionsAName(warning, cards))
                continue;
            String text = warning;
            if (text.length() > MAX_WARNING_LENGTH)
                text = text.substring(0, MAX_WARNING_LENGTH);
            kept.add(text);
        }
        return kept;
    }

    private static boolean mentionsAName(String text, List<ExploreCard> cards) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (var card : cards) {
            if (!card.name().isBlank() && lower.contains(card.name().toLowerCase(Locale.ROOT)))
                return true;
        }
        return false;
    }
}
