package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.routing.DeparturePlanner;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RoutingProvider;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Profile("!document-worker")
@Service
public class ExploreRestPlanning {
    private static final Logger LOG = LoggerFactory.getLogger(ExploreRestPlanning.class);

    public record Request(ExploreRequest context, String placeId, Instant leaveAt, String restingPlaceId, TravelMode travelToRestMode) {

        public TravelMode effectiveTravelToRestMode() {
            return travelToRestMode == null ? context.mode() : travelToRestMode;
        }
    }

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

    public Result assess(Long tripId, Request request, Long actorId) {
        var result = assessPlan(tripId, request, actorId);
        logWhenNotVerified(tripId, result);
        return result;
    }

    private static void logWhenNotVerified(Long tripId, Result result) {
        if ("VERIFIED".equals(result.status())) return;
        LOG.info("EXPLORE rest-plan not verified: trip={}, status={}, minutes={}, leaveRestBy={}, reasons={}", tripId, result.status(),
                result.availableMinutes(), result.leaveRestBy(), result.warnings());
    }

    private Result assessPlan(Long tripId, Request request, Long actorId) {
        if (request == null || request.context() == null || request.context().opportunity() == null
                || request.context().workflow() == ExploreRequest.Workflow.OPEN_ENDED
                || !PlaceIds.isValid(request.placeId()) || request.restingPlaceId() != null && !PlaceIds.isValid(request.restingPlaceId())
                || request.leaveAt() == null)
            throw new IllegalArgumentException("Select a bounded exploration plan and when you will stop exploring.");
        var input = request.context();
        ExploreRequestValidator.validate(input);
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
        // Never route a new plan from a past departure.
        var plan = new RestPlan(request, input, snapshot, window, input.effectiveOnwardMode(input.mode()));
        var problem = checkVisit(tripId, actorId, plan, departure);
        if (problem != null)
            return problem;
        try (var permit = guard.beginComparison(tripId, actorId, List.of("REST_PLAN", request), Instant.now())) {
            budget.begin("rest-plan", actorId);
            try {
                var value = assessLegs(plan);
                if (!snapshot(tripId, input, Instant.now()).schedule().revision().equals(snapshot.schedule().revision()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "The schedule changed during rest planning. Refresh the selected plan.");
                if (refreshedDeparture)
                    value = withDepartureWarning(value);
                permit.succeeded();
                return value;
            } catch (ProviderUnavailableException unavailable) {
                // Quota failures retain their structured HTTP/retry semantics.
                if (!"PROVIDER_UNAVAILABLE".equals(unavailable.code()))
                    throw unavailable;
                return stopped("UNVERIFIED", request, unavailable.getMessage(), snapshot.schedule().revision());
            } finally {
                budget.end();
            }
        }
    }

    private static final class RestPlan {
        final Request request;
        final ExploreRequest input;
        final FreeTimeOpportunities.Snapshot snapshot;
        final FreeTimeOpportunities.Opportunity window;
        final TravelMode onwardMode;
        VisitFeasibility candidate;
        boolean candidateVerified;
        Commitment resolved;
        Coordinates from;
        Instant arrival;
        final List<RouteEstimate> legs = new ArrayList<>();

        RestPlan(Request request, ExploreRequest input, FreeTimeOpportunities.Snapshot snapshot,
                FreeTimeOpportunities.Opportunity window, TravelMode onwardMode) {
            this.request = request;
            this.input = input;
            this.snapshot = snapshot;
            this.window = window;
            this.onwardMode = onwardMode;
        }

        String revision() {
            return snapshot.schedule().revision();
        }

        Instant requiredArrivalAt() {
            return resolved == null ? null : resolved.requiredArrivalAt();
        }

        Instant restArrival() {
            return request.restingPlaceId() == null ? null : arrival;
        }
    }

    private Result checkVisit(Long tripId, Long actorId, RestPlan p, Instant departure) {
        var request = p.request;
        var input = p.input;
        var comparison = new ExploreScenarios.Request(input, List.of(request.placeId()),
                List.of(new ExploreScenarios.Scenario("Selected rest plan", input.mode(), departure, input.minimumVisitMinutes(), null,
                        input.repositioningMode(), p.onwardMode)));
        // A detour validates the visit first, then its actual legs below; a hypothetical direct transfer is not evidence for it.
        var compared = request.restingPlaceId() == null ? scenarios.compare(tripId, comparison, actorId)
                : scenarios.assessRestVisit(tripId, comparison, actorId);
        var alternative = compared.alternatives().getFirst();
        if (alternative.candidates().isEmpty())
            return stopped("UNVERIFIED", request, "The selected exploration plan could not be verified.", p.revision());
        var candidate = alternative.candidates().getFirst();
        Duration minimum = Duration.ofMinutes(input.minimumVisitMinutes() == null ? 0 : input.minimumVisitMinutes());
        if (candidate.place().verifiedDuration() != null && candidate.place().durationSource() != null
                && candidate.place().verifiedDuration().compareTo(minimum) > 0)
            minimum = candidate.place().verifiedDuration();
        if (candidate.status() == VisitFeasibility.Status.INFEASIBLE)
            return stopped("INFEASIBLE", request,
                    "The exploration plan is infeasible; resolve its scheduling or travel constraints first.", p.revision());
        if (candidate.visitStartsAt() == null || candidate.visitEndsAt() == null)
            return stopped("UNVERIFIED", request, "The exploration plan's routing or visiting times are unverified.", p.revision());
        if (request.leaveAt().isBefore(candidate.visitStartsAt().plus(minimum)) || request.leaveAt().isAfter(candidate.visitEndsAt()))
            return stopped("INFEASIBLE", request,
                    "The chosen finish does not fit the selected place's travel, opening hours or required visit duration.",
                    p.revision());
        p.candidate = candidate;
        p.candidateVerified = candidate.status() == VisitFeasibility.Status.FEASIBLE;
        return null;
    }

    private Result assessLegs(RestPlan p) {
        var stop = resolveNextCommitment(p);
        if (stop != null)
            return stop;
        stop = routeToRestingPlace(p);
        if (stop != null)
            return stop;
        return routeToNextCommitment(p);
    }

    private Result resolveNextCommitment(RestPlan p) {
        var next = p.window.after();
        if (next == null)
            return null;
        var selected = p.input.commitmentOverride();
        var selection = selected != null && Objects.equals(selected.itineraryItemId(), next.itineraryItemId())
                ? selected.selection()
                : CommitmentContext.Selection.forItem(next.itineraryItemId());
        var resolution = commitments.resolveScheduled(
                p.snapshot.commitmentsWithId(next.itineraryItemId()),
                new CommitmentContext(p.input.userId(), null, selection, p.snapshot.clarifications()), p.request.leaveAt(),
                Instant.now().plusSeconds(30));
        if (!resolution.status().equals("READY"))
            return stopped("UNVERIFIED", p.request,
                    "Confirm the upcoming commitment's destination, timezone and required arrival before relying on this plan.",
                    p.revision());
        p.resolved = resolution.next();
        return null;
    }

    private Result routeToRestingPlace(RestPlan p) {
        p.from = p.candidate.place().coordinates();
        p.arrival = p.request.leaveAt();
        if (p.request.restingPlaceId() == null)
            return null;
        var rest = places.destination(p.request.restingPlaceId());
        if (!PlaceDestination.isVerified(rest, p.request.restingPlaceId()))
            return result("UNVERIFIED", p.request, null, null, p.requiredArrivalAt(), null,
                    p.legs, List.of("The selected resting location could not be verified."), p.revision());
        var transfer = routes.route(p.from, rest.coordinates(), p.request.effectiveTravelToRestMode(), p.arrival, null);
        if (transfer.isEmpty() || !valid(transfer.get(), p.arrival))
            return result("UNVERIFIED", p.request, null, null, p.requiredArrivalAt(), null,
                    p.legs, List.of("Travel to the resting location is unverified."), p.revision());
        p.legs.add(transfer.get());
        p.arrival = transfer.get().arrivalAt();
        p.from = rest.coordinates();
        return null;
    }

    private Result routeToNextCommitment(RestPlan p) {
        var resolved = p.resolved;
        if (resolved == null)
            return result(p.candidateVerified ? "NO_NEXT_COMMITMENT" : "UNVERIFIED", p.request,
                    p.restArrival(), null, null, null, p.legs,
                    List.of("No upcoming commitment establishes a rest or preparation deadline. No sleep duration is claimed."),
                    p.revision());
        if (!p.arrival.isBefore(resolved.requiredArrivalAt()))
            return result("INFEASIBLE", p.request, p.restArrival(), null,
                    resolved.requiredArrivalAt(), 0L, p.legs,
                    List.of("Travel leaves no time to reach the next commitment by its required arrival."),
                    p.revision());
        if (!resolved.hasLocation())
            return result("UNVERIFIED", p.request, p.restArrival(), null, resolved.requiredArrivalAt(), null, p.legs,
                    List.of(CommitmentResolver.NO_LOCATION_WARNING), p.revision());
        var onward = departures.latestDeparture(p.from, resolved.destination(), p.onwardMode, p.arrival, resolved.requiredArrivalAt(),
                Instant.now().plusSeconds(30));
        if (onward.isEmpty() || !onward.get().timingVerified() || !onward.get().route().warnings().isEmpty())
            return result("UNVERIFIED", p.request, p.restArrival(), null,
                    resolved.requiredArrivalAt(), null, p.legs,
                    List.of("Departure-dependent travel to the next commitment is unverified."),
                    p.revision());
        var onwardPlan = onward.get();
        p.legs.add(onwardPlan.route());
        long minutes = Duration.between(p.arrival, onwardPlan.latestDepartureAt()).toMinutes();
        var warnings = new ArrayList<String>();
        warnings.add(p.request.restingPlaceId() == null
                ? "Remaining scheduling time after direct-transfer allowance; no resting location or sleep duration is assumed."
                : "Time at your chosen resting location is potential rest/preparation time, not guaranteed sleep.");
        if (minutes < p.snapshot.schedule().hours().minimumRestMinutes())
            warnings.add("Only " + Math.max(0, minutes) + " minutes remain before you must leave for the next commitment.");
        if (!p.candidateVerified)
            warnings.add("The exploration recommendation still has unresolved evidence; this complete plan is not verified.");
        return result(minutes < 0 ? "INFEASIBLE" : p.candidateVerified ? "VERIFIED" : "UNVERIFIED", p.request,
                p.restArrival(), onwardPlan.latestDepartureAt(), resolved.requiredArrivalAt(),
                Math.max(0, minutes), p.legs, warnings, p.revision());
    }

    private static Result withDepartureWarning(Result value) {
        var warnings = new ArrayList<>(value.warnings());
        warnings.add(
                "Your original start has passed. Travel was reassessed from the current time using the available location "
                        + "evidence.");
        return new Result(value.status(), value.explorationEndsAt(), value.restingArrivalAt(), value.leaveRestBy(),
                value.requiredArrivalAt(), value.availableMinutes(), value.restingLocationSelected(), value.routes(),
                List.copyOf(warnings), value.scheduleRevision(), value.expiresAt(), value.travelToRestMode(),
                value.onwardMode());
    }

    private static Result stopped(String status, Request request, String message, String revision) {
        return result(status, request, null, null, null, null, List.of(), List.of(message), revision);
    }

    private FreeTimeOpportunities.Snapshot snapshot(Long tripId, ExploreRequest input, Instant now) {
        return opportunities.snapshot(tripId, input.userId(), ExploreRequestValidator.timeZoneClarifications(input),
                input.opportunity().completedAt(), input.opportunity().expectedEnds(), now);
    }

    private static boolean valid(RouteEstimate route, Instant departure) {
        return !route.departureAt().isBefore(departure) && !route.arrivalAt().isBefore(route.departureAt()) && route.warnings().isEmpty();
    }

    private static Result result(String status, Request request, Instant restArrival, Instant leave, Instant deadline, Long minutes,
            List<RouteEstimate> routes, List<String> warnings, String revision) {
        return new Result(status, request.leaveAt(), restArrival, leave, deadline, minutes, request.restingPlaceId() != null,
                List.copyOf(routes), warnings, revision, Instant.now().plusSeconds(300),
                request.restingPlaceId() == null ? null : request.effectiveTravelToRestMode(),
                request.context().effectiveOnwardMode(request.context().mode()));
    }
}
