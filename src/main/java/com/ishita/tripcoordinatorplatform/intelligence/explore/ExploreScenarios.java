package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.ExplanationKind;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Explicit, bounded scenarios. Place IDs are rehydrated once, never client-supplied route/hour facts. */
@Profile("!document-worker")
@Service
public class ExploreScenarios {
    public record Scenario(String name, TravelMode mode, Instant departureAt, Integer minimumVisitMinutes, Integer arrivalLeadMinutes,
            TravelMode repositioningMode, TravelMode onwardMode) {
        Scenario resolved(ExploreRequest context) {
            return new Scenario(name, mode, departureAt, minimumVisitMinutes, arrivalLeadMinutes,
                    repositioningMode == null ? context.effectiveRepositioningMode(mode) : repositioningMode,
                    onwardMode == null ? context.effectiveOnwardMode(mode) : onwardMode);
        }

        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public ExploreRequest.JourneyModes journeyModes() {
            return new ExploreRequest.JourneyModes(repositioningMode == null ? mode : repositioningMode, mode,
                    onwardMode == null ? mode : onwardMode);
        }
    }

    public record Request(ExploreRequest context, List<String> placeIds, List<Scenario> scenarios) {}

    public record Alternative(Scenario inputs, Commitment commitment, List<VisitFeasibility> candidates, String contextStatus,
            List<String> warnings, List<ExploreComparison.Facts> facts, List<OpenEndedAssessment> openEnded,
            ExplorationStartPlanner.Plan explorationStart) {}

    public record Comparison(String placeId, String scenario, Long visitingMinutesChange, String explanation, int scenarioIndex,
            ExploreComparison.Difference difference) {}

    public record DestinationComparison(int scenarioIndex, String firstPlaceId, String secondPlaceId,
            ExploreComparison.Difference difference, String explanation) {}

    public record Response(Instant assessedAt, Instant expiresAt, String scheduleRevision, List<Alternative> alternatives,
            List<Comparison> comparisons, List<DestinationComparison> destinationComparisons, UUID requestId) {}

    private final FreeTimeOpportunities opportunities;
    private final CommitmentResolver resolver;
    private final PlacesProvider places;
    private final FeasibilityEngine feasibility;
    private final GoogleRequestBudget budget;
    private final ExploreRequestGuard guard;
    private final int locationMaxAge;

    public ExploreScenarios(FreeTimeOpportunities opportunities, CommitmentResolver resolver, PlacesProvider places,
            FeasibilityEngine feasibility,
            GoogleRequestBudget budget, ExploreRequestGuard guard,
            @Value("${app.explore.location-max-age-seconds:300}") int locationMaxAge) {
        this.locationMaxAge = locationMaxAge;
        this.opportunities = opportunities;
        this.resolver = resolver;
        this.places = places;
        this.feasibility = feasibility;
        this.budget = budget;
        this.guard = guard;
    }

    public Response compare(Long tripId, Request request, Long actorId) {
        return compare(tripId, request, actorId, false);
    }

    /** Internal check; never an HTTP option to bypass onward feasibility. */
    Response assessRestVisit(Long tripId, Request request, Long actorId) {
        return compare(tripId, request, actorId, true);
    }

    private record Run(Long tripId, Request request, boolean restVisitOnly, Instant now, Instant deadline, List<Scenario> scenarios,
            Map<Long, String> clarifications, FreeTimeOpportunities.Snapshot snapshot, boolean noNext, ExploreRequest input,
            boolean fresh, FreeTimeOpportunities.Opportunity window) {}

    private Response compare(Long tripId, Request request, Long actorId, boolean restVisitOnly) {
        checkRequest(request, restVisitOnly);
        ExploreRequestValidator.validate(request.context());
        Instant now = Instant.now(), deadline = now.plusSeconds(45);
        var context = request.context();
        var scenarioInputs = request.scenarios().stream().map(scenario -> scenario == null ? null : scenario.resolved(context)).toList();
        var clarifications = ExploreRequestValidator.timeZoneClarifications(context);
        budget.begin(context.originPlaceId() == null ? "comparison" : "comparison-origin", actorId);
        try {
            var snapshot = readSchedule(tripId, context, clarifications, now);
            var selectedWindow = context.opportunity() == null ? null : opportunities.require(snapshot.schedule(), context.opportunity());
            checkSelectedWindow(context, selectedWindow, snapshot.schedule());
            try (var permit = guard.beginComparison(tripId, actorId, restVisitOnly ? List.of("REST_VISIT", request) : request, now)) {
                checkScenarios(context, scenarioInputs, selectedWindow, now);
                final boolean noNext = restVisitOnly || selectedWindow != null && selectedWindow.constrainingCommitment() == null;
                checkCommitmentChoice(context, scenarioInputs, selectedWindow, noNext);
                final var input = OriginLocationResolver.resolve(context, places, budget);
                boolean fresh = ExploreRequestValidator.isFresh(input.location(), now, locationMaxAge);
                final var window = EndingLocationResolver.resolve(selectedWindow, input, now, places, budget);
                var run = new Run(tripId, request, restVisitOnly, now, deadline, scenarioInputs, clarifications, snapshot, noNext,
                        input, fresh, window);
                return compareCandidates(run, permit);
            }
        } finally {
            budget.end();
        }
    }

    private static void checkRequest(Request request, boolean restVisitOnly) {
        if (restVisitOnly && (request == null || request.context() == null || request.context().opportunity() == null
                || request.context().workflow() == ExploreRequest.Workflow.OPEN_ENDED))
            throw new IllegalArgumentException("Rest visit assessment requires a bounded selected window.");
        if (request == null || request.context() == null || request.context().userId() == null
                || request.placeIds() == null || request.placeIds().isEmpty() || request.placeIds().size() > 2
                || !request.placeIds().stream().allMatch(PlaceIds::isValid)
                || new HashSet<>(request.placeIds()).size() != request.placeIds().size()
                || request.scenarios() == null || request.scenarios().isEmpty() || request.scenarios().size() > 3)
            throw new IllegalArgumentException("Compare one or two candidate IDs in up to three explicit scenarios.");
    }

    private FreeTimeOpportunities.Snapshot readSchedule(Long tripId, ExploreRequest context, Map<Long, String> clarifications,
            Instant now) {
        return budget.timed("scheduleRead",
                () -> opportunities.snapshot(tripId, context.userId(), clarifications,
                        ExploreLookups.completedAt(context.opportunity()), ExploreLookups.expectedEnds(context.opportunity()), now));
    }

    private static void checkSelectedWindow(ExploreRequest context, FreeTimeOpportunities.Opportunity selectedWindow,
            FreeTimeOpportunities.Schedule schedule) {
        ExplorationStartPlanner.validateContext(context, selectedWindow);
        ExploreRequestValidator.validateContinuationContext(context, schedule.revision());
        if (selectedWindow != null && context.commitmentOverride() != null && (selectedWindow.constrainingCommitment() == null
                || !selectedWindow.constrainingCommitment().itineraryItemId().equals(context.commitmentOverride().itineraryItemId())))
            throw new IllegalArgumentException("Arrival settings must belong to the selected opportunity commitment.");
    }

    private static void checkScenarios(ExploreRequest context, List<Scenario> scenarioInputs,
            FreeTimeOpportunities.Opportunity selectedWindow, Instant now) {
        for (var scenario : scenarioInputs) {
            if (scenario == null || scenario.mode() == null || scenario.departureAt() == null
                    || scenario.departureAt().isBefore(now.minusSeconds(5))
                    || selectedWindow != null && (scenario.departureAt().isBefore(selectedWindow.earliestStart())
                            || !scenario.departureAt().isBefore(selectedWindow.latestEnd()))
                    || scenario.minimumVisitMinutes() != null
                            && (scenario.minimumVisitMinutes() < 1 || scenario.minimumVisitMinutes() > 1440)
                    || scenario.arrivalLeadMinutes() != null
                            && (scenario.arrivalLeadMinutes() < 0 || scenario.arrivalLeadMinutes() > 1440))
                throw new IllegalArgumentException("Invalid departure, mode, visiting minimum or arrival buffer for this opportunity.");
            if (context.workflow() == ExploreRequest.Workflow.OPEN_ENDED && scenario.arrivalLeadMinutes() != null)
                throw new IllegalArgumentException("Open-ended scenarios have no commitment arrival buffer.");
        }
    }

    private static void checkCommitmentChoice(ExploreRequest context, List<Scenario> scenarioInputs,
            FreeTimeOpportunities.Opportunity selectedWindow, boolean noNext) {
        for (var scenario : scenarioInputs) {
            if (noNext && scenario.arrivalLeadMinutes() != null)
                throw new IllegalArgumentException("This window has no onward commitment buffer.");
            if (context.workflow() != ExploreRequest.Workflow.OPEN_ENDED && !noNext && selectedWindow == null
                    && context.commitmentOverride() == null)
                throw new IllegalArgumentException("Retain the selected commitment ID when comparing scenarios.");
        }
    }

    private Response compareCandidates(Run run, ExploreRequestGuard.Permit permit) {
        var candidates = loadCandidates(run.request());
        List<Alternative> alternatives = new ArrayList<>();
        for (var scenario : run.scenarios())
            alternatives.add(assessScenario(run, candidates, scenario));
        checkScheduleUnchanged(run);
        var comparisons = compareToBaseline(run, alternatives);
        var destinationComparisons = compareDestinations(run.request(), candidates, alternatives);
        if (alternatives.stream().noneMatch(a -> FeasibilityEngine.routingUnavailable(a.contextStatus(), a.openEnded(), a.candidates())))
            permit.succeeded();
        return new Response(run.now(), expiration(run, alternatives), run.snapshot().schedule().revision(), List.copyOf(alternatives),
                List.copyOf(comparisons), List.copyOf(destinationComparisons), budget.usage().requestId());
    }

    private List<PlaceCandidate> loadCandidates(Request request) {
        List<PlaceCandidate> candidates = budget.timed("placeFacts", () -> budget.parallel(request.placeIds(), places::candidate));
        // Places looked up again by ID lose what the search knew (interests, found-by-sights), so they are
        // not judged for interest relevance again; roads and junctions are still refused.
        for (var candidate : candidates)
            if (ActivityRelevance.notVisitableReason(candidate) != null)
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A selected place is no longer somewhere to visit. Refresh recommendations before comparing.");
        return candidates;
    }

    private Alternative assessScenario(Run run, List<PlaceCandidate> candidates, Scenario scenario) {
        var resolution = resolveNextCommitment(run, scenario);
        if (resolution != null && !resolution.status().equals("READY"))
            return new Alternative(scenario, resolution.next(), List.of(), resolution.status(), resolution.warnings(), List.of(),
                    List.of(), null);
        var window = run.window();
        Instant end = window == null ? null : window.latestEnd();
        if (resolution != null && (end == null || resolution.next().requiredArrivalAt().isBefore(end)))
            end = resolution.next().requiredArrivalAt();
        final Instant limit = end;
        var start = budget.timed("repositioning",
                () -> ExplorationStartPlanner.calculate(
                        run.input().withModeOverrides(scenario.repositioningMode(), scenario.onwardMode())
                                .withRequestedStart(scenario.departureAt()),
                        window, scenario.mode(), scenario.departureAt(), run.now(), limit, feasibility));
        if (!start.status().equals("READY"))
            return startNotReady(run, candidates, scenario, resolution, start, limit);
        boolean deviceCannotKnowStart = start.explorationAt().isAfter(run.now().plusSeconds(300))
                && run.input().location().source() == LocationObservation.Source.DEVICE;
        boolean positionFresh = run.fresh() && !deviceCannotKnowStart;
        if (run.input().workflow() == ExploreRequest.Workflow.OPEN_ENDED)
            return openEndedAlternative(run, candidates, scenario, start, positionFresh);
        return boundedAlternative(run, candidates, scenario, resolution, start, limit, positionFresh);
    }

    private CommitmentResolver.Resolution resolveNextCommitment(Run run, Scenario scenario) {
        var input = run.input();
        if (input.workflow() == ExploreRequest.Workflow.OPEN_ENDED || run.noNext())
            return null;
        var window = run.window();
        var override = input.commitmentOverride();
        Long itemId = window == null ? override == null ? null : override.itineraryItemId()
                : window.constrainingCommitment().itineraryItemId();
        if (itemId == null)
            throw new IllegalArgumentException("Retain the selected commitment ID when comparing scenarios.");
        var selection = new CommitmentContext.Selection(itemId,
                override == null ? null : override.destination(), override == null ? null : override.timeZone(),
                scenario.arrivalLeadMinutes(), override == null ? null : override.placeId());
        var resolved = budget.timed("commitmentResolution",
                () -> resolver.resolveScheduled(
                        run.snapshot().commitmentsWithId(itemId),
                        new CommitmentContext(input.userId(), null, selection, run.clarifications()),
                        scenario.departureAt(), run.deadline()));
        if (window != null && resolved.next() != null && resolved.next().startsAt() != null
                && !resolved.next().startsAt().equals(window.constrainingCommitment().start()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Verified timezone changes this opportunity. Refresh its item-specific timezone before comparing.");
        return resolved;
    }

    private Alternative startNotReady(Run run, List<PlaceCandidate> candidates, Scenario scenario,
            CommitmentResolver.Resolution resolution, ExplorationStartPlanner.Plan start, Instant limit) {
        if (run.input().workflow() == ExploreRequest.Workflow.OPEN_ENDED)
            ExplorationStartPlanner.requireReady(start);
        var status = start.status().equals("INFEASIBLE") ? VisitFeasibility.Status.INFEASIBLE : VisitFeasibility.Status.CONDITIONAL;
        var values = candidates.stream()
                .map(place -> new VisitFeasibility(place, status, null, null, null, null, null,
                        List.of(new VisitFeasibility.Reason("EXPLORATION_START_" + start.status(), start.warnings().getFirst())),
                        start.warnings().getFirst(), ExplanationKind.SCHEDULE_FACTS))
                .toList();
        return new Alternative(scenario, resolution == null ? null : resolution.next(), values,
                "START_" + start.status(), start.warnings(),
                values.stream().map(value -> ExploreComparison.withStart(ExploreComparison.facts(value, null, limit), start)).toList(),
                List.of(), start);
    }

    private Alternative openEndedAlternative(Run run, List<PlaceCandidate> candidates, Scenario scenario,
            ExplorationStartPlanner.Plan start, boolean positionFresh) {
        final Instant departure = start.explorationAt();
        var values = budget.timed("scenarioRoutes",
                () -> budget.parallel(candidates,
                        candidate -> feasibility.assessOpenEnded(candidate, run.input().location(), positionFresh,
                                scenario.mode(), scenario.minimumVisitMinutes(), departure, run.deadline())));
        return new Alternative(scenario, null, List.of(), "OPEN_ENDED",
                List.of("Outbound travel and hours evidence only; no schedule-fit or onward-route assessment."),
                values.stream().map(value -> ExploreComparison.withStart(ExploreComparison.facts(value, departure), start)).toList(),
                List.copyOf(values), start);
    }

    private Alternative boundedAlternative(Run run, List<PlaceCandidate> candidates, Scenario scenario,
            CommitmentResolver.Resolution resolution, ExplorationStartPlanner.Plan start, Instant limit, boolean positionFresh) {
        final Instant departure = start.explorationAt();
        var window = run.window();
        var values = budget
                .timed("scenarioRoutes",
                        () -> budget.parallel(candidates, candidate -> run.noNext()
                                ? feasibility.assessWithoutNextCommitment(candidate, run.input().location(),
                                        positionFresh, scenario.mode(), scenario.minimumVisitMinutes(), departure,
                                        window.latestEnd(), run.deadline())
                                : feasibility.assess(candidate, run.input().location(), positionFresh, scenario.mode(),
                                        scenario.onwardMode(), resolution.next(), scenario.minimumVisitMinutes(),
                                        departure, run.deadline(), window == null ? null : window.latestEnd())))
                .stream().map(value -> estimatedAvailability(value, window)).toList();
        return new Alternative(scenario, resolution == null ? null : resolution.next(),
                List.copyOf(values),
                run.restVisitOnly() ? "REST_VISIT_ONLY" : run.noNext() ? "WINDOW_WITHOUT_NEXT_COMMITMENT" : resolution.status(),
                run.noNext() ? window.reasons() : resolution.warnings(),
                values.stream().map(value -> ExploreComparison
                        .withStart(ExploreComparison.facts(value, departure, limit), start)).toList(),
                List.of(), start);
    }

    private void checkScheduleUnchanged(Run run) {
        var input = run.input();
        if (!budget.timed("scheduleRevalidation",
                () -> opportunities.read(run.tripId(), input.userId(), run.clarifications(),
                        ExploreLookups.completedAt(input.opportunity()), ExploreLookups.expectedEnds(input.opportunity()),
                        Instant.now()))
                .revision().equals(run.snapshot().schedule().revision()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The itinerary changed during comparison. Refresh opportunities.");
    }

    private static List<Comparison> compareToBaseline(Run run, List<Alternative> alternatives) {
        var baseline = alternatives.getFirst();
        List<Comparison> comparisons = new ArrayList<>();
        for (int index = 0; index < alternatives.size(); index++) {
            var alternative = alternatives.get(index);
            for (var facts : alternative.facts()) {
                var previous = baseline.facts().stream().filter(c -> c.placeId().equals(facts.placeId())).findFirst()
                        .orElse(null);
                if (previous == null)
                    continue;
                var difference = ExploreComparison.difference(previous, facts);
                Long delta = difference.visitingMinutesChange();
                comparisons.add(new Comparison(facts.placeId(), alternative.inputs().name(), delta,
                        run.input().workflow() == ExploreRequest.Workflow.OPEN_ENDED
                                ? "Compare outbound travel and hours evidence; no available visiting window exists."
                                : delta == null ? "Visiting-time difference is unverified."
                                        : delta == 0 ? "Same available visiting time as baseline."
                                                : Math.abs(delta) + " minutes " + (delta > 0 ? "more" : "less")
                                                        + " than baseline.",
                        index, difference));
            }
        }
        return comparisons;
    }

    private static List<DestinationComparison> compareDestinations(Request request, List<PlaceCandidate> candidates,
            List<Alternative> alternatives) {
        List<DestinationComparison> destinationComparisons = new ArrayList<>();
        if (request.placeIds().size() != 2)
            return destinationComparisons;
        for (int index = 0; index < alternatives.size(); index++) {
            var alternative = alternatives.get(index);
            var first = alternative.facts().stream().filter(c -> c.placeId().equals(request.placeIds().getFirst()))
                    .findFirst().orElse(null);
            var second = alternative.facts().stream().filter(c -> c.placeId().equals(request.placeIds().get(1)))
                    .findFirst().orElse(null);
            if (first != null && second != null) {
                var difference = ExploreComparison.difference(first, second);
                String firstName = candidates.stream().filter(c -> c.id().equals(first.placeId())).findFirst()
                        .orElseThrow().name();
                String secondName = candidates.stream().filter(c -> c.id().equals(second.placeId())).findFirst()
                        .orElseThrow().name();
                destinationComparisons.add(new DestinationComparison(index, first.placeId(), second.placeId(),
                        difference, ExploreComparison.tradeOff(firstName, secondName, difference, first, second,
                                alternative.inputs().mode())));
            }
        }
        return destinationComparisons;
    }

    private static Instant expiration(Run run, List<Alternative> alternatives) {
        Instant expiration = run.fresh() && run.input().location().observedAt().plusSeconds(300).isBefore(run.now().plusSeconds(300))
                ? run.input().location().observedAt().plusSeconds(300)
                : run.now().plusSeconds(300);
        if (run.window() != null && run.window().latestEnd().isBefore(expiration))
            expiration = run.window().latestEnd();
        for (var alternative : alternatives)
            if (alternative.commitment() != null && alternative.commitment().requiredArrivalAt() != null
                    && alternative.commitment().requiredArrivalAt().isBefore(expiration))
                expiration = alternative.commitment().requiredArrivalAt();
        return expiration;
    }

    private static VisitFeasibility estimatedAvailability(VisitFeasibility value, FreeTimeOpportunities.Opportunity window) {
        if (window == null || !window.status().equals("ESTIMATED_AVAILABILITY") || value.status() == VisitFeasibility.Status.INFEASIBLE)
            return value;
        var reasons = new ArrayList<>(value.reasons());
        reasons.add(new VisitFeasibility.Reason("EXPECTED_END_UNVERIFIED",
                "This plan depends on your expected activity end, not confirmed completion."));
        return new VisitFeasibility(value.place(), VisitFeasibility.Status.CONDITIONAL, value.visitStartsAt(), value.visitEndsAt(),
                value.availableVisitMinutes(), value.outbound(), value.returnPlan(), List.copyOf(reasons), value.explanation(),
                value.explanationKind());
    }

}
