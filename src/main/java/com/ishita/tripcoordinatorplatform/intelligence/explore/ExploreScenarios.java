package com.ishita.tripcoordinatorplatform.intelligence.explore;

import org.springframework.context.annotation.Profile;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.*;
import com.ishita.tripcoordinatorplatform.intelligence.planning.*;
import com.ishita.tripcoordinatorplatform.intelligence.places.*;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;

/** Explicit, bounded scenarios. Place IDs are rehydrated once, never client-supplied route/hour facts. */
/**
 * Compares one or two candidate places across up to three explicit travel scenarios (mode, departure time, minimum visit length) for a
 * selected free-time window, without saving anything.
 */
@Profile("!document-worker")
@Service
public class ExploreScenarios {
    /**
     * One what-if: a travel mode, a departure time, the shortest visit wanted and the arrival lead time, with optional separate modes for
     * repositioning and onward travel.
     */
    public record Scenario(String name, TravelMode mode, Instant departureAt, Integer minimumVisitMinutes, Integer arrivalLeadMinutes,
            TravelMode repositioningMode, TravelMode onwardMode) {
        public Scenario(String name, TravelMode mode, Instant departureAt, Integer minimumVisitMinutes, Integer arrivalLeadMinutes) {
            this(name, mode, departureAt, minimumVisitMinutes, arrivalLeadMinutes, null, null);
        }

        /** Fills in the repositioning and onward modes from the request when the scenario does not set them. */
        Scenario resolved(ExploreRequest context) {
            return new Scenario(name, mode, departureAt, minimumVisitMinutes, arrivalLeadMinutes,
                    repositioningMode == null ? context.effectiveRepositioningMode(mode) : repositioningMode,
                    onwardMode == null ? context.effectiveOnwardMode(mode) : onwardMode);
        }

        /** The modes for the journey: getting there, the main mode and the onward trip, each defaulting to the main mode. */
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public ExploreRequest.JourneyModes journeyModes() {
            return new ExploreRequest.JourneyModes(repositioningMode == null ? mode : repositioningMode, mode,
                    onwardMode == null ? mode : onwardMode);
        }
    }

    /** What to compare: the Explore context, the place IDs (one or two) and the scenarios. */
    public record Request(ExploreRequest context, List<String> placeIds, List<Scenario> scenarios) {}

    /** The result for one scenario: the commitment it was checked against and the feasibility of each candidate place. */
    public record Alternative(Scenario inputs, Commitment commitment, List<VisitFeasibility> candidates, String contextStatus,
            List<String> warnings, List<ExploreComparison.Facts> facts, List<OpenEndedAssessment> openEnded,
            ExplorationStartPlanner.Plan explorationStart) {
        public Alternative(Scenario inputs, Commitment commitment, List<VisitFeasibility> candidates, String contextStatus,
                List<String> warnings, List<ExploreComparison.Facts> facts, List<OpenEndedAssessment> openEnded) {
            this(inputs, commitment, candidates, contextStatus, warnings, facts, openEnded, null);
        }

        /** Returns a copy of the alternative with the given exploration start plan. */
        public Alternative withStart(ExplorationStartPlanner.Plan plan) {
            return new Alternative(inputs, commitment, candidates, contextStatus, warnings, facts, openEnded, plan);
        }

        public Alternative(Scenario inputs, Commitment commitment, List<VisitFeasibility> candidates, String contextStatus,
                List<String> warnings, List<ExploreComparison.Facts> facts) {
            this(inputs, commitment, candidates, contextStatus, warnings, facts, List.of());
        }
    }

    /** How a place differs between scenarios, with a plain explanation. */
    public record Comparison(String placeId, String scenario, Long visitingMinutesChange, String explanation, int scenarioIndex,
            ExploreComparison.Difference difference) {}

    /** How two places compare within one scenario. */
    public record DestinationComparison(int scenarioIndex, String firstPlaceId, String secondPlaceId,
            ExploreComparison.Difference difference, String explanation) {}

    /** The full comparison: when it was made, when it expires, the schedule revision and the alternatives. */
    public record Response(Instant assessedAt, Instant expiresAt, String scheduleRevision, List<Alternative> alternatives,
            List<Comparison> comparisons, List<DestinationComparison> destinationComparisons, UUID requestId) {
        public Response(Instant assessedAt, Instant expiresAt, String scheduleRevision, List<Alternative> alternatives,
                List<Comparison> comparisons, List<DestinationComparison> destinationComparisons) {
            this(assessedAt, expiresAt, scheduleRevision, alternatives, comparisons, destinationComparisons, null);
        }
    }

    private final FreeTimeOpportunities opportunities;
    private final CommitmentResolver resolver;
    private final PlacesProvider places;
    private final FeasibilityEngine feasibility;
    private final GoogleRequestBudget budget;
    private final ExploreRequestGuard guard;

    /** Creates the service with the schedule, commitment, places, routing and budget helpers it needs. */
    public ExploreScenarios(FreeTimeOpportunities opportunities, CommitmentResolver resolver, PlacesProvider places,
            FeasibilityEngine feasibility,
            GoogleRequestBudget budget, ExploreRequestGuard guard) {
        this.opportunities = opportunities;
        this.resolver = resolver;
        this.places = places;
        this.feasibility = feasibility;
        this.budget = budget;
        this.guard = guard;
    }

    /** Compares the candidates for the user named in the request. */
    public Response compare(Long tripId, Request request) {
        return compare(tripId, request, request.context() == null ? null : request.context().userId());
    }

    /** Compares the candidates on behalf of the given user. */
    public Response compare(Long tripId, Request request, Long actorId) {
        return compare(tripId, request, actorId, false);
    }

    /** Internal selected-rest-plan visit check, never an HTTP option to bypass onward feasibility. */
    Response assessRestVisit(Long tripId, Request request, Long actorId) {
        return compare(tripId, request, actorId, true);
    }

    /**
     * Checks the request (one or two valid place IDs, one to three scenarios, and a bounded window when only a rest visit is assessed) and
     * builds the comparison.
     */
    private Response compare(Long tripId, Request request, Long actorId, boolean restVisitOnly) {
        if (restVisitOnly && (request == null || request.context() == null || request.context().opportunity() == null
                || request.context().workflow() == ExploreRequest.Workflow.OPEN_ENDED))
            throw new IllegalArgumentException("Rest visit assessment requires a bounded selected window.");
        if (request == null || request.context() == null || request.context().userId() == null
                || request.placeIds() == null || request.placeIds().isEmpty() || request.placeIds().size() > 2
                || request.placeIds().stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,255}"))
                || new HashSet<>(request.placeIds()).size() != request.placeIds().size()
                || request.scenarios() == null || request.scenarios().isEmpty() || request.scenarios().size() > 3)
            throw new IllegalArgumentException("Compare one or two candidate IDs in up to three explicit scenarios.");
        ExploreService.validate(request.context());
        Instant now = Instant.now(), deadline = now.plusSeconds(45);
        var context = request.context();
        var scenarioInputs = request.scenarios().stream().map(scenario -> scenario == null ? null : scenario.resolved(context)).toList();
        var clarifications = new HashMap<Long, String>();
        if (context.timeZoneClarifications() != null)
            for (var c : context.timeZoneClarifications()) {
                if (c == null || c.itineraryItemId() == null || c.timeZone() == null || !ZoneId.getAvailableZoneIds().contains(c.timeZone())
                        || clarifications.put(c.itineraryItemId(), c.timeZone()) != null)
                    throw new IllegalArgumentException("Invalid item timezone clarification");
            }
        budget.begin(context.originPlaceId() == null ? "comparison" : "comparison-origin", actorId);
        try {
            var snapshot = budget.timed("scheduleRead",
                    () -> context.opportunity() == null || context.opportunity().expectedEnds().isEmpty()
                            ? opportunities.snapshot(tripId, context.userId(), clarifications,
                                    context.opportunity() == null ? Map.of() : context.opportunity().completedAt(), now)
                            : opportunities.snapshot(tripId, context.userId(), clarifications, context.opportunity().completedAt(),
                                    context.opportunity().expectedEnds(), now));
            var schedule = snapshot.schedule();
            var selectedWindow = context.opportunity() == null ? null : opportunities.require(snapshot.schedule(), context.opportunity());
            ExplorationStartPlanner.validateContext(context, selectedWindow);
            ExploreService.validateContinuationContext(context, schedule.revision());
            if (selectedWindow != null && context.commitmentOverride() != null && (selectedWindow.constrainingCommitment() == null
                    || !selectedWindow.constrainingCommitment().itineraryItemId().equals(context.commitmentOverride().itineraryItemId())))
                throw new IllegalArgumentException("Arrival settings must belong to the selected opportunity commitment.");
            try (var permit = guard.beginComparison(tripId, actorId, restVisitOnly ? List.of("REST_VISIT", request) : request, now)) {
                for (var scenario : scenarioInputs) {
                    if (scenario == null || scenario.mode() == null || scenario.departureAt() == null
                            || scenario.departureAt().isBefore(now.minusSeconds(5))
                            || selectedWindow != null && (scenario.departureAt().isBefore(selectedWindow.earliestStart())
                                    || !scenario.departureAt().isBefore(selectedWindow.latestEnd()))
                            || scenario.minimumVisitMinutes() != null
                                    && (scenario.minimumVisitMinutes() < 1 || scenario.minimumVisitMinutes() > 1440)
                            || scenario.arrivalLeadMinutes() != null
                                    && (scenario.arrivalLeadMinutes() < 0 || scenario.arrivalLeadMinutes() > 1440))
                        throw new IllegalArgumentException(
                                "Invalid departure, mode, visiting minimum or arrival buffer for this opportunity.");
                    if (context.workflow() == ExploreRequest.Workflow.OPEN_ENDED && scenario.arrivalLeadMinutes() != null)
                        throw new IllegalArgumentException("Open-ended scenarios have no commitment arrival buffer.");
                }
                final boolean noNext = restVisitOnly || selectedWindow != null && selectedWindow.constrainingCommitment() == null;
                for (var scenario : scenarioInputs) {
                    if (noNext && scenario.arrivalLeadMinutes() != null)
                        throw new IllegalArgumentException("This window has no onward commitment buffer.");
                    if (context.workflow() != ExploreRequest.Workflow.OPEN_ENDED && !noNext && selectedWindow == null
                            && context.commitmentOverride() == null)
                        throw new IllegalArgumentException("Retain the selected commitment ID when comparing scenarios.");
                }
                final var input = OriginLocationResolver.resolve(context, places, budget);
                boolean fresh = !input.location().observedAt().isBefore(now.minusSeconds(300))
                        && !input.location().observedAt().isAfter(now.plusSeconds(60))
                        && (input.location().accuracyMeters() == null || input.location().accuracyMeters() <= 500)
                        && (input.location()
                                .source() != com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation.Source.DEVICE
                                || input.location().accuracyMeters() != null);
                final var window = EndingLocationResolver.resolve(selectedWindow, input, now, places, budget);
                java.util.function.Supplier<Response> comparison = () -> {
                    List<PlaceCandidate> candidates = budget.timed("placeFacts",
                            () -> budget.parallel(request.placeIds(), places::candidate));
                    for (var candidate : candidates)
                        if (!CandidateSelection.relevant(candidate,
                                input.preference() == null ? ExplorePreference.ANYTHING : input.preference(), input.intent()))
                            throw new ResponseStatusException(HttpStatus.CONFLICT,
                                    "Selected destination no longer has supported activity relevance for these interests. "
                                            + "Refresh recommendations before comparing.");
                    List<Alternative> alternatives = new ArrayList<>();
                    List<Comparison> comparisons = new ArrayList<>();
                    for (var scenario : scenarioInputs) {
                        CommitmentResolver.Resolution resolved = null;
                        if (input.workflow() != ExploreRequest.Workflow.OPEN_ENDED && !noNext) {
                            var override = input.commitmentOverride();
                            Long itemId = window == null ? override == null ? null : override.itineraryItemId()
                                    : window.constrainingCommitment().itineraryItemId();
                            if (itemId == null)
                                throw new IllegalArgumentException("Retain the selected commitment ID when comparing scenarios.");
                            var selection = new CommitmentContext.Selection(itemId,
                                    override == null ? null : override.destination(), override == null ? null : override.timeZone(),
                                    scenario.arrivalLeadMinutes(), override == null ? null : override.placeId());
                            resolved = budget.timed("commitmentResolution",
                                    () -> resolver.resolveScheduled(
                                            snapshot.commitments().stream().filter(item -> item.id().equals(itemId)).toList(),
                                            new CommitmentContext(input.userId(), null, selection, clarifications),
                                            scenario.departureAt(), deadline));
                            if (window != null && resolved.next() != null && resolved.next().startsAt() != null
                                    && !resolved.next().startsAt().equals(window.constrainingCommitment().start()))
                                throw new ResponseStatusException(HttpStatus.CONFLICT,
                                        "Verified timezone changes this opportunity. Refresh its item-specific timezone before "
                                                + "comparing.");
                            if (!resolved.status().equals("READY")) {
                                alternatives.add(new Alternative(scenario, resolved.next(), List.of(), resolved.status(),
                                        resolved.warnings(), List.of()));
                                continue;
                            }
                        }
                        final var resolution = resolved;
                        Instant end = window == null ? null : window.latestEnd();
                        if (resolution != null && (end == null || resolution.next().requiredArrivalAt().isBefore(end)))
                            end = resolution.next().requiredArrivalAt();
                        final Instant limit = end;
                        var start = budget.timed("repositioning",
                                () -> ExplorationStartPlanner.calculate(
                                        input.withModeOverrides(scenario.repositioningMode(), scenario.onwardMode())
                                                .withRequestedStart(scenario.departureAt()),
                                        window, scenario.mode(), scenario.departureAt(), now, limit, feasibility));
                        if (!start.status().equals("READY")) {
                            if (input.workflow() == ExploreRequest.Workflow.OPEN_ENDED)
                                ExplorationStartPlanner.requireReady(start);
                            var status = start.status().equals("INFEASIBLE") ? VisitFeasibility.Status.INFEASIBLE
                                    : VisitFeasibility.Status.CONDITIONAL;
                            var values = candidates.stream()
                                    .map(place -> new VisitFeasibility(place, status, null, null, null, null, null,
                                            List.of(new VisitFeasibility.Reason("EXPLORATION_START_" + start.status(),
                                                    start.warnings().getFirst())),
                                            start.warnings().getFirst()))
                                    .toList();
                            alternatives.add(new Alternative(scenario, resolution == null ? null : resolution.next(), values,
                                    "START_" + start.status(), start.warnings(),
                                    values.stream().map(value -> ExploreComparison
                                            .withStart(ExploreComparison.facts(value, null, limit), start)).toList())
                                    .withStart(start));
                            continue;
                        }
                        final Instant departure = start.explorationAt();
                        boolean positionFresh = fresh && !(departure.isAfter(now.plusSeconds(300)) && input.location()
                                .source() == com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation.Source.DEVICE);
                        if (input.workflow() == ExploreRequest.Workflow.OPEN_ENDED) {
                            var values = budget.timed("scenarioRoutes",
                                    () -> budget.parallel(candidates,
                                            candidate -> feasibility.assessOpenEnded(candidate, input.location(), positionFresh,
                                                    scenario.mode(), scenario.minimumVisitMinutes(), departure, deadline)));
                            alternatives.add(new Alternative(scenario, null, List.of(), "OPEN_ENDED",
                                    List.of("Outbound travel and hours evidence only; no schedule-fit or onward-route assessment."),
                                    values.stream().map(
                                            value -> ExploreComparison.withStart(ExploreComparison.facts(value, departure), start))
                                            .toList(),
                                    List.copyOf(values)).withStart(start));
                            continue;
                        }
                        var values = budget
                                .timed("scenarioRoutes",
                                        () -> budget.parallel(candidates, candidate -> noNext
                                                ? feasibility.assessWithoutNextCommitment(candidate, input.location(),
                                                        positionFresh, scenario.mode(), scenario.minimumVisitMinutes(), departure,
                                                        window.latestEnd(), deadline)
                                                : feasibility.assess(candidate, input.location(), positionFresh, scenario.mode(),
                                                        scenario.onwardMode(), resolution.next(), scenario.minimumVisitMinutes(),
                                                        departure, deadline, window == null ? null : window.latestEnd())))
                                .stream().map(value -> estimatedAvailability(value, window)).toList();
                        alternatives.add(new Alternative(scenario, resolution == null ? null : resolution.next(),
                                List.copyOf(values),
                                restVisitOnly ? "REST_VISIT_ONLY" : noNext ? "WINDOW_WITHOUT_NEXT_COMMITMENT" : resolution.status(),
                                noNext ? window.reasons() : resolution.warnings(),
                                values.stream().map(value -> ExploreComparison
                                        .withStart(ExploreComparison.facts(value, departure, limit), start)).toList())
                                .withStart(start));
                    }
                    if (!budget.timed("scheduleRevalidation",
                            () -> (input.opportunity() == null || input.opportunity().expectedEnds().isEmpty()
                                    ? opportunities.read(tripId, input.userId(), clarifications,
                                            input.opportunity() == null ? Map.of() : input.opportunity().completedAt(),
                                            Instant.now())
                                    : opportunities.read(tripId, input.userId(), clarifications, input.opportunity().completedAt(),
                                            input.opportunity().expectedEnds(), Instant.now())))
                            .revision().equals(schedule.revision()))
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "The itinerary changed during comparison. Refresh opportunities.");
                    var baseline = alternatives.getFirst();
                    List<DestinationComparison> destinationComparisons = new ArrayList<>();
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
                                    input.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                                            ? "Compare outbound travel and hours evidence; no available visiting window exists."
                                            : delta == null ? "Visiting-time difference is unverified."
                                                    : delta == 0 ? "Same available visiting time as baseline."
                                                            : Math.abs(delta) + " minutes " + (delta > 0 ? "more" : "less")
                                                                    + " than baseline.",
                                    index, difference));
                        }
                        if (request.placeIds().size() == 2) {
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
                    }
                    boolean unavailable = alternatives.stream()
                            .anyMatch(a -> a.contextStatus().equals("DESTINATION_LOOKUP_UNAVAILABLE")
                                    || a.openEnded().stream()
                                            .anyMatch(c -> c.reasons().stream()
                                                    .anyMatch(r -> r.code().equals("ROUTING_PROVIDER_UNAVAILABLE")))
                                    || a.candidates().stream().anyMatch(c -> c.reasons().stream()
                                            .anyMatch(r -> r.code().equals("ROUTING_PROVIDER_UNAVAILABLE"))));
                    if (!unavailable)
                        permit.succeeded();
                    Instant expiration = fresh && input.location().observedAt().plusSeconds(300).isBefore(now.plusSeconds(300))
                            ? input.location().observedAt().plusSeconds(300)
                            : now.plusSeconds(300);
                    if (window != null && window.latestEnd().isBefore(expiration))
                        expiration = window.latestEnd();
                    for (var alternative : alternatives)
                        if (alternative.commitment() != null && alternative.commitment().requiredArrivalAt() != null
                                && alternative.commitment().requiredArrivalAt().isBefore(expiration))
                            expiration = alternative.commitment().requiredArrivalAt();
                    return new Response(now, expiration, schedule.revision(), List.copyOf(alternatives), List.copyOf(comparisons),
                            List.copyOf(destinationComparisons), budget.usage().requestId());
                };
                return comparison.get();
            }
        } finally {
            budget.end();
        }
    }

    /**
     * When the window depends on the user's expected end time, turns a possible visit into a conditional one with a reason saying the end
     * is not confirmed.
     */
    private static VisitFeasibility estimatedAvailability(VisitFeasibility value, FreeTimeOpportunities.Opportunity window) {
        if (window == null || !window.status().equals("ESTIMATED_AVAILABILITY") || value.status() == VisitFeasibility.Status.INFEASIBLE)
            return value;
        var reasons = new ArrayList<>(value.reasons());
        reasons.add(new VisitFeasibility.Reason("EXPECTED_END_UNVERIFIED",
                "This plan depends on your expected activity end, not confirmed completion."));
        return new VisitFeasibility(value.place(), VisitFeasibility.Status.CONDITIONAL, value.visitStartsAt(), value.visitEndsAt(),
                value.availableVisitMinutes(), value.outbound(), value.returnPlan(), List.copyOf(reasons), value.explanation());
    }

}
