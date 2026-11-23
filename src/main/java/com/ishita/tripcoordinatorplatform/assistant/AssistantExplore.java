package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExplorePlace;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreStatus;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreRequest;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreResponse;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationFilters;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationNotes;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Builds the Explore request for the assistant and turns the Explore response into what the model sees and what the screen shows.
 * The model gets place IDs and facts about the visit only; names, addresses and links go into cards that live for one reply.
 */
public final class AssistantExplore {
    public static final int MAX_PLACES = 10;
    private static final int MAX_WARNINGS = 10;
    private static final int MAX_WARNING_LENGTH = 300;

    private AssistantExplore() {}

    public record Attribution(String name, String uri) {}

    /** Google content for one place. Never stored; the screen keeps it in memory for the live reply. */
    public record Card(String placeId, String name, String address, String mapsUri, VisitFeasibility.Status status,
            Long travelMinutes, Instant visitStartsAt, Instant visitEndsAt, Instant opensAt, Instant closesAt, boolean usualHours,
            List<Attribution> attributions) {}

    public record Mapped(ExploreOutcome outcome, List<Card> cards) {}

    /** Empty when the window gives no start point; the traveller then sets one in Explore. */
    public static Optional<ExploreRequest> request(Long actorId, FreeTimeOpportunities.Opportunity window, String scheduleRevision,
            TravellerPreferences preferences, Instant now) {
        Coordinates start = startPoint(window);
        if (start == null)
            return Optional.empty();
        var location = new LocationObservation(start, LocationObservation.Source.SELECTED, now, null);
        var selection = new FreeTimeOpportunities.Selection(window.id(), scheduleRevision, null, null);
        return Optional.of(new ExploreRequest(actorId, location, travelMode(preferences), null, null, null, null, null, null, null,
                selection, null, ExploreRequest.Workflow.AUTO, null, null, null, null, null));
    }

    private static Coordinates startPoint(FreeTimeOpportunities.Opportunity window) {
        if (window.suggestedOrigin() != null)
            return window.suggestedOrigin();
        if (window.before() != null && !window.before().flight())
            return window.before().coordinates();
        return null;
    }

    /** The first saved travel mode that Explore understands, otherwise walking. */
    static TravelMode travelMode(TravellerPreferences preferences) {
        if (preferences == null || preferences.travelModes() == null)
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

    public static Mapped result(ExploreResponse response) {
        var visits = new ArrayList<>(response.feasible());
        visits.addAll(response.conditional());
        var places = new ArrayList<ExplorePlace>();
        var cards = new ArrayList<Card>();
        for (var visit : visits) {
            if (places.size() == MAX_PLACES)
                break;
            var place = visit.place();
            if (place == null || !PlaceIds.isValid(place.id()))
                continue;
            var opening = openingAt(place, visit.visitStartsAt());
            boolean usual = opening != null && visit.visitEndsAt() != null
                    && place.hours().kindFor(visit.visitEndsAt()) == PlaceCandidate.HoursKind.USUAL;
            Instant opensAt = opening == null ? null : opening.opensAt();
            Instant closesAt = opening == null ? null : opening.closesAt();
            Long travel = minutes(visit.outbound());
            places.add(new ExplorePlace(place.id(), whyItFits(place, response.recommendation()), visit.status(), travel,
                    visit.visitStartsAt(), visit.visitEndsAt(), opensAt, closesAt, usual));
            cards.add(new Card(place.id(), place.name(), place.address(), place.mapsUri(), visit.status(), travel,
                    visit.visitStartsAt(), visit.visitEndsAt(), opensAt, closesAt, usual, attributions(place, visit.outbound())));
        }
        var status = places.isEmpty() ? ExploreStatus.NOTHING_FITS : ExploreStatus.FOUND;
        var outcome = new ExploreOutcome(status, List.of(), places, warnings(response, cards));
        return new Mapped(outcome, cards);
    }

    // Built from the traveller's own words and the kind of place, so no Google name can reach the model or the saved answer.
    private static String whyItFits(PlaceCandidate place, RecommendationNotes notes) {
        var fit = notes == null || notes.placeFits() == null ? null : notes.placeFits().get(place.id());
        var parts = new ArrayList<String>();
        if (fit != null && fit.matchedInterests() != null && !fit.matchedInterests().isEmpty())
            parts.add("matches your interests: " + String.join(", ", fit.matchedInterests()));
        if (fit != null && fit.kindGroup() != null && !fit.kindGroup().isBlank())
            parts.add("kind: " + fit.kindGroup());
        return parts.isEmpty() ? "fits the free time" : String.join("; ", parts);
    }

    private static PlaceCandidate.OpeningInterval openingAt(PlaceCandidate place, Instant at) {
        if (at == null || place.hours() == null || place.hours().intervals() == null)
            return null;
        for (var interval : place.hours().intervals()) {
            if (!at.isBefore(interval.opensAt()) && at.isBefore(interval.closesAt()))
                return interval;
        }
        return null;
    }

    private static Long minutes(RouteEstimate route) {
        if (route == null || route.departureAt() == null || route.arrivalAt() == null)
            return null;
        return (Duration.between(route.departureAt(), route.arrivalAt()).toSeconds() + 59) / 60;
    }

    private static List<Attribution> attributions(PlaceCandidate place, RouteEstimate route) {
        var all = new ArrayList<Attribution>();
        if (place.attributions() != null)
            place.attributions().forEach(a -> all.add(new Attribution(a.name(), a.uri())));
        if (route != null && route.attributions() != null)
            route.attributions().forEach(a -> all.add(new Attribution(a.name(), a.uri())));
        return all;
    }

    // A warning that mentions a card's name is dropped, so the model never sees a Google name.
    private static List<String> warnings(ExploreResponse response, List<Card> cards) {
        var kept = new ArrayList<String>();
        for (String warning : response.warnings() == null ? List.<String>of() : response.warnings()) {
            if (kept.size() == MAX_WARNINGS)
                break;
            if (warning == null || warning.isBlank() || mentionsAName(warning, cards))
                continue;
            kept.add(warning.length() > MAX_WARNING_LENGTH ? warning.substring(0, MAX_WARNING_LENGTH) : warning);
        }
        return kept;
    }

    private static boolean mentionsAName(String text, List<Card> cards) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (var card : cards) {
            if (card.name() != null && !card.name().isBlank() && lower.contains(card.name().toLowerCase(Locale.ROOT)))
                return true;
        }
        return false;
    }
}
