package com.ishita.tripcoordinatorplatform.intelligence.explore;

import org.springframework.context.annotation.Profile;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.*;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.*;
import com.ishita.tripcoordinatorplatform.intelligence.routing.*;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;

/** On-demand assessment of one chosen plan; no rest routes are added to discovery candidates. */
@Profile("!document-worker")
@Service
public class ExploreRestPlanning {
    /** What to assess: the Explore context, the chosen place, when to leave it, the resting place and the mode to get there. */
    public record Request(ExploreRequest context, String placeId, Instant leaveAt, String restingPlaceId, TravelMode travelToRestMode) {
        /** The same request using the Explore mode to travel to the resting place. */
        public Request(ExploreRequest context, String placeId, Instant leaveAt, String restingPlaceId) {
            this(context, placeId, leaveAt, restingPlaceId, null);
        }

        /** The mode for travelling to the resting place: the one given, otherwise the Explore mode. */
        public TravelMode effectiveTravelToRestMode() {
            return travelToRestMode == null ? context.mode() : travelToRestMode;
        }
    }

    /**
     * The outcome: whether the plan works, when exploring ends, when to arrive at the rest and leave it, the minutes available, the routes
     * used and any warnings.
     */
    public record Result(String status, Instant explorationEndsAt, Instant restingArrivalAt, Instant leaveRestBy,
            Instant requiredArrivalAt, Long availableMinutes, boolean restingLocationSelected,
            List<RouteEstimate> routes, List<String> warnings, String scheduleRevision, Instant expiresAt, TravelMode travelToRestMode,
            TravelMode onwardMode) {}

    private final ExploreScenarios scenarios;
    private final FreeTimeOpportunities opportunities;
    private final CommitmentResolver commitments;
    private final PlacesProvider places;
    private final DeparturePlanner departures;
    private final RoutingProvider routes;
    private final GoogleRequestBudget budget;
    private final ExploreRequestGuard guard;

    /** Creates the service with the scenario, schedule, commitment, place, routing and budget helpers it needs. */
    public ExploreRestPlanning(ExploreScenarios scenarios, FreeTimeOpportunities opportunities, CommitmentResolver commitments,
            PlacesProvider places, DeparturePlanner departures, RoutingProvider routes, GoogleRequestBudget budget,
            ExploreRequestGuard guard) {
        this.scenarios = scenarios;
        this.opportunities = opportunities;
        this.commitments = commitments;
        this.places = places;
        this.departures = departures;
        this.routes = routes;
        this.budget = budget;
        this.guard = guard;
    }

    /**
     * Assesses one chosen plan: visit the place, then go to the resting place and leave in time for the next commitment. Run only on
     * demand for that plan.
     */
    public Result assess(Long tripId, Request request, Long actorId) {
        if (request == null || request.context() == null || request.context().opportunity() == null
                || request.context().workflow() == ExploreRequest.Workflow.OPEN_ENDED
                || !identity(request.placeId()) || request.restingPlaceId() != null && !identity(request.restingPlaceId())
                || request.leaveAt() == null)
            throw new IllegalArgumentException("Select a bounded exploration plan and when you will stop exploring.");
        var input = request.context();
        ExploreService.validate(input);
        Instant now = Instant.now();
        var snapshot = snapshot(tripId, input, now);
        var window = opportunities.require(snapshot.schedule(), input.opportunity());
        if (request.leaveAt().isBefore(now) || !request.leaveAt().isAfter(window.earliestStart())
                || request.leaveAt().isAfter(window.latestEnd()))
            throw new IllegalArgumentException("The chosen finish must be within the applicable exploration window.");
        Instant departure = input.startContext() != null && input.startContext().requestedAt() != null ? input.startContext().requestedAt()
                : input.departureAt();
        if (departure == null)
            departure = window.earliestStart().isAfter(now) ? window.earliestStart() : now;
        boolean refreshedDeparture = departure.isBefore(now) && !window.earliestStart().isAfter(now);
        if (refreshedDeparture)
            departure = now.plusSeconds(5);
        // Like Compare's current-window refresh, never route a new plan from a past departure.
        // Reuse actual candidate routing, opening hours, minimum visit and adjusted-start validation.
        var onwardMode = input.effectiveOnwardMode(input.mode());
        var comparison = new ExploreScenarios.Request(input, List.of(request.placeId()),
                List.of(new ExploreScenarios.Scenario("Selected rest plan", input.mode(), departure, input.minimumVisitMinutes(), null,
                        input.repositioningMode(), onwardMode)));
        // A detour validates the visit first, then its actual legs below; a hypothetical direct transfer is not evidence for it.
        var compared = request.restingPlaceId() == null ? scenarios.compare(tripId, comparison, actorId)
                : scenarios.assessRestVisit(tripId, comparison, actorId);
        var alternative = compared.alternatives().getFirst();
        if (alternative.candidates().isEmpty())
            return result("UNVERIFIED", request, null, null, null, null, List.of(),
                    List.of("The selected exploration plan could not be verified."), snapshot.schedule().revision());
        var candidate = alternative.candidates().getFirst();
        Duration minimum = Duration.ofMinutes(input.minimumVisitMinutes() == null ? 0 : input.minimumVisitMinutes());
        if (candidate.place().verifiedDuration() != null && candidate.place().durationSource() != null
                && candidate.place().verifiedDuration().compareTo(minimum) > 0)
            minimum = candidate.place().verifiedDuration();
        if (candidate.status() == VisitFeasibility.Status.INFEASIBLE)
            return result("INFEASIBLE", request, null, null, null, null, List.of(),
                    List.of("The exploration plan is infeasible; resolve its scheduling or travel constraints first."),
                    snapshot.schedule().revision());
        if (candidate.visitStartsAt() == null || candidate.visitEndsAt() == null)
            return result("UNVERIFIED", request, null, null, null, null, List.of(),
                    List.of("The exploration plan's routing or visiting times are unverified."), snapshot.schedule().revision());
        if (request.leaveAt().isBefore(candidate.visitStartsAt().plus(minimum)) || request.leaveAt().isAfter(candidate.visitEndsAt()))
            return result("INFEASIBLE", request, null, null, null, null, List.of(),
                    List.of("The chosen finish does not fit the selected place's travel, opening hours or required visit duration."),
                    snapshot.schedule().revision());
        boolean candidateVerified = candidate.status() == VisitFeasibility.Status.FEASIBLE;
        try (var permit = guard.beginComparison(tripId, actorId, List.of("REST_PLAN", request), Instant.now())) {
            budget.begin("rest-plan", actorId);
            try {
                java.util.function.Supplier<Result> assessment = () -> {
                    var next = window.after();
                    Commitment resolved = null;
                    if (next != null) {
                        var selected = input.commitmentOverride();
                        var selection = selected != null && Objects.equals(selected.itineraryItemId(), next.itineraryItemId())
                                ? new CommitmentContext.Selection(selected.itineraryItemId(), selected.destination(), selected.timeZone(),
                                        selected.arrivalLeadMinutes(), selected.placeId())
                                : new CommitmentContext.Selection(next.itineraryItemId(), null, null, null, null);
                        var resolution = commitments.resolveScheduled(
                                snapshot.commitments().stream().filter(i -> i.id().equals(next.itineraryItemId())).toList(),
                                new CommitmentContext(input.userId(), null, selection, snapshot.clarifications()), request.leaveAt(),
                                Instant.now().plusSeconds(30));
                        if (!resolution.status().equals("READY"))
                            return result("UNVERIFIED", request, null, null, null, null, List.of(), List.of(
                                    "Confirm the upcoming commitment's destination, timezone and required arrival before relying on this "
                                            + "plan."),
                                    snapshot.schedule().revision());
                        resolved = resolution.next();
                    }
                    var from = candidate.place().coordinates();
                    Instant arrival = request.leaveAt();
                    var legs = new ArrayList<RouteEstimate>();
                    if (request.restingPlaceId() != null) {
                        var rest = places.destination(request.restingPlaceId());
                        if (rest == null || !request.restingPlaceId().equals(rest.id()) || rest.coordinates() == null)
                            return result("UNVERIFIED", request, null, null, resolved == null ? null : resolved.requiredArrivalAt(), null,
                                    legs, List.of("The selected resting location could not be verified."), snapshot.schedule().revision());
                        var transfer = routes.route(from, rest.coordinates(), request.effectiveTravelToRestMode(), arrival, null);
                        if (transfer.isEmpty() || !valid(transfer.get(), arrival))
                            return result("UNVERIFIED", request, null, null, resolved == null ? null : resolved.requiredArrivalAt(), null,
                                    legs, List.of("Travel to the resting location is unverified."), snapshot.schedule().revision());
                        legs.add(transfer.get());
                        arrival = transfer.get().arrivalAt();
                        from = rest.coordinates();
                    }
                    if (resolved == null)
                        return result(candidateVerified ? "NO_NEXT_COMMITMENT" : "UNVERIFIED", request,
                                request.restingPlaceId() == null ? null : arrival, null, null, null, legs,
                                List.of("No upcoming commitment establishes a rest or preparation deadline. No sleep duration is claimed."),
                                snapshot.schedule().revision());
                    if (!arrival.isBefore(resolved.requiredArrivalAt()))
                        return result("INFEASIBLE", request, request.restingPlaceId() == null ? null : arrival, null,
                                resolved.requiredArrivalAt(), 0L, legs,
                                List.of("Travel leaves no time to reach the next commitment by its required arrival."),
                                snapshot.schedule().revision());
                    var onward = departures.latestDeparture(from, resolved.destination(), onwardMode, arrival, resolved.requiredArrivalAt(),
                            Instant.now().plusSeconds(30));
                    if (onward.isEmpty() || !onward.get().timingVerified() || !onward.get().route().warnings().isEmpty())
                        return result("UNVERIFIED", request, request.restingPlaceId() == null ? null : arrival, null,
                                resolved.requiredArrivalAt(), null, legs,
                                List.of("Departure-dependent travel to the next commitment is unverified."),
                                snapshot.schedule().revision());
                    var onwardPlan = onward.get();
                    legs.add(onwardPlan.route());
                    long minutes = Duration.between(arrival, onwardPlan.latestDepartureAt()).toMinutes();
                    var warnings = new ArrayList<String>();
                    warnings.add(request.restingPlaceId() == null
                            ? "Remaining scheduling time after direct-transfer allowance; no resting location or sleep duration is assumed."
                            : "Time at your chosen resting location is potential rest/preparation time, not guaranteed sleep.");
                    if (minutes < snapshot.schedule().hours().minimumRestMinutes())
                        warnings.add("Only " + Math.max(0, minutes) + " minutes remain before you must leave for the next commitment.");
                    if (!candidateVerified)
                        warnings.add("The exploration recommendation still has unresolved evidence; this complete plan is not verified.");
                    return result(minutes < 0 ? "INFEASIBLE" : candidateVerified ? "VERIFIED" : "UNVERIFIED", request,
                            request.restingPlaceId() == null ? null : arrival, onwardPlan.latestDepartureAt(), resolved.requiredArrivalAt(),
                            Math.max(0, minutes), legs, warnings, snapshot.schedule().revision());
                };
                var value = assessment.get();
                if (!snapshot(tripId, input, Instant.now()).schedule().revision().equals(snapshot.schedule().revision()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "The schedule changed during rest planning. Refresh the selected plan.");
                if (refreshedDeparture) {
                    var warnings = new ArrayList<>(value.warnings());
                    warnings.add(
                            "Your original start has passed. Travel was reassessed from the current time using the available location "
                                    + "evidence.");
                    value = new Result(value.status(), value.explorationEndsAt(), value.restingArrivalAt(), value.leaveRestBy(),
                            value.requiredArrivalAt(), value.availableMinutes(), value.restingLocationSelected(), value.routes(),
                            List.copyOf(warnings), value.scheduleRevision(), value.expiresAt(), value.travelToRestMode(),
                            value.onwardMode());
                }
                permit.succeeded();
                return value;
            } catch (ProviderUnavailableException unavailable) {
                // Quota failures retain their structured HTTP/retry semantics.
                if (!"PROVIDER_UNAVAILABLE".equals(unavailable.code()))
                    throw unavailable;
                return result("UNVERIFIED", request, null, null, null, null, List.of(), List.of(unavailable.getMessage()),
                        snapshot.schedule().revision());
            } finally {
                budget.end();
            }
        }
    }

    /** Reads the traveler's schedule using the completed and expected end times from the selected window. */
    private FreeTimeOpportunities.Snapshot snapshot(Long tripId, ExploreRequest input, Instant now) {
        var zones = new HashMap<Long, String>();
        if (input.timeZoneClarifications() != null)
            input.timeZoneClarifications().forEach(c -> zones.put(c.itineraryItemId(), c.timeZone()));
        return opportunities.snapshot(tripId, input.userId(), zones, input.opportunity().completedAt(), input.opportunity().expectedEnds(),
                now);
    }

    private static boolean identity(String id) { return id != null && id.matches("[A-Za-z0-9_-]{1,255}"); }

    /** True when the route has a departure no earlier than the given time and no warnings. */
    private static boolean valid(RouteEstimate route, Instant departure) {
        return !route.departureAt().isBefore(departure) && !route.arrivalAt().isBefore(route.departureAt()) && route.warnings().isEmpty();
    }

    /** Builds a result with the given status and times. */
    private static Result result(String status, Request request, Instant restArrival, Instant leave, Instant deadline, Long minutes,
            List<RouteEstimate> routes, List<String> warnings, String revision) {
        return new Result(status, request.leaveAt(), restArrival, leave, deadline, minutes, request.restingPlaceId() != null,
                List.copyOf(routes), warnings, revision, Instant.now().plusSeconds(300),
                request.restingPlaceId() == null ? null : request.effectiveTravelToRestMode(),
                request.context().effectiveOnwardMode(request.context().mode()));
    }
}
