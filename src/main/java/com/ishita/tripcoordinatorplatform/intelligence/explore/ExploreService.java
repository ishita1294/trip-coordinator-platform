package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.explore.PlaceSearch.SearchProgress;
import com.ishita.tripcoordinatorplatform.intelligence.explore.PlaceSearch.SearchSetup;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.AreaDescription;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationContext;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Profile("!document-worker")
@Service
public class ExploreService {
    private final CommitmentResolver commitments;
    private final FreeTimeOpportunities opportunities;
    private final PlacesProvider places;
    private final FeasibilityEngine feasibility;
    private final int radius, locationMaxAge;
    private final ExploreRequestGuard requestGuard;
    private final GoogleRequestBudget googleBudget;
    private final RecommendationService recommendations;
    private final ExploreResponseBuilder responses;
    private final ExploreLookups lookups;
    private final PlaceSearch placeSearch;

    public ExploreService(CommitmentResolver commitments, PlacesProvider places, FeasibilityEngine feasibility,
            @Value("${app.explore.radius-meters:2000}") int radius,
            @Value("${app.explore.location-max-age-seconds:300}") int locationMaxAge,
            ExploreRequestGuard requestGuard,
            GoogleRequestBudget googleBudget,
            FreeTimeOpportunities opportunities,
            RecommendationService recommendations, ExploreResponseBuilder responses, ExploreLookups lookups,
            PlaceSearch placeSearch) {
        this.opportunities = opportunities;
        this.requestGuard = requestGuard;
        this.googleBudget = googleBudget;
        this.commitments = commitments;
        this.places = places;
        this.feasibility = feasibility;
        this.recommendations = recommendations;
        this.responses = responses;
        this.lookups = lookups;
        this.placeSearch = placeSearch;
        if (radius < 100 || radius > 5000 || locationMaxAge < 1) {
            throw new IllegalArgumentException("Invalid EXPLORE cost/freshness safeguards");
        }
        this.radius = radius;
        this.locationMaxAge = locationMaxAge;
    }

    /** {@code usePreferences=false} ignores preferences; hidden and planned places stay out. */
    public ExploreResponse explore(Long tripId, ExploreRequest request, Long actorId, boolean usePreferences) {
        return explore(tripId, request, actorId, () -> recommendations.contextFor(tripId, actorId, usePreferences), null);
    }

    /** A schedule built by the caller, and how to build it again to check it hasn't changed during the search. */
    public record SuppliedSchedule(FreeTimeOpportunities.Snapshot snapshot, Supplier<FreeTimeOpportunities.Snapshot> reread) {}

    /** Searches a group's shared free time with their combined preferences instead of the actor's own. */
    public ExploreResponse exploreForGroup(Long tripId, ExploreRequest request, Long actorId, RecommendationContext preferences,
            SuppliedSchedule supplied) {
        return explore(tripId, request, actorId, () -> preferences, supplied);
    }

    private ExploreResponse explore(Long tripId, ExploreRequest request, Long actorId, Supplier<RecommendationContext> preferences,
            SuppliedSchedule supplied) {
        ExploreRequestValidator.validate(request);
        Instant now = Instant.now();
        if (request.location() != null && request.location().observedAt().isAfter(now.plusSeconds(60))) {
            throw new IllegalArgumentException("Location observation timestamp is in the future");
        }
        boolean fresh = ExploreRequestValidator.isFresh(request.location(), now, locationMaxAge);
        try (var permit = requestGuard.begin(tripId, actorId, request, fresh, now)) {
            googleBudget.begin(request.originPlaceId() == null ? "discovery" : "discovery-origin", actorId);
            try {
                var response = search(tripId, request, fresh, now, preferences.get(), supplied);
                if (!response.routingUnavailable())
                    permit.succeeded();
                return response;
            } finally {
                googleBudget.end();
            }
        }
    }

    private ExploreResponse search(Long tripId, ExploreRequest input, boolean fresh, Instant now,
            RecommendationContext rec, SuppliedSchedule supplied) {
        Instant deadline = now.plusSeconds(45);
        var commitmentContext = ExploreRequestValidator.commitmentContext(input);
        var snapshot = googleBudget.timed("scheduleRead",
                () -> supplied != null ? supplied.snapshot()
                        : lookups.scheduleSnapshot(tripId, input, commitmentContext.timeZoneClarifications(), now));
        var schedule = snapshot.schedule();
        var selectedWindow = input.opportunity() == null ? null : opportunities.require(snapshot.schedule(), input.opportunity());
        ExploreRequestValidator.checkSelectedWindow(input, selectedWindow);
        final var selectedContext = ExploreRequestValidator.selectedContext(input, selectedWindow, commitmentContext);
        Instant requestedDeparture = ExploreRequestValidator.requestedDeparture(input, selectedWindow, now);
        ExploreRequestValidator.checkRequestedStart(input, selectedWindow, now);
        ExploreRequestValidator.checkFreeFromTime(input, snapshot, requestedDeparture);
        var continuation = input.continuation();
        ExploreRequestValidator.checkContinuation(input, schedule.revision(), radius);
        final var request = resolveOrigin(input, rec);
        if (input.originPlaceId() != null)
            fresh = true; // Fresh provider observation, never the saved identity alone.
        var resolution = resolveNextCommitment(request, selectedWindow, snapshot, selectedContext, requestedDeparture, deadline);
        boolean openEnded = request.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                || (request.workflow() != ExploreRequest.Workflow.COMMITMENT_AWARE && selectedWindow == null
                        && resolution.status().equals("NO_FUTURE_COMMITMENT"));
        if (openEnded)
            resolution = new CommitmentResolver.Resolution(null, "OPEN_ENDED", List.of(), List.of());
        boolean futureDevice = ExploreRequestValidator.deviceCannotKnowStart(request, requestedDeparture, now);
        if (futureDevice)
            fresh = false;
        List<String> warnings = searchWarnings(resolution, selectedWindow, futureDevice, openEnded, fresh);
        if (!openEnded && !resolution.status().equals("WINDOW_WITHOUT_NEXT_COMMITMENT")
                && (resolution.next() == null || !resolution.status().equals("READY"))) {
            return responses.response(now, request, fresh, resolution, "NOT_RUN", warnings, List.of(), List.of(), 0);
        }
        final var window = EndingLocationResolver.resolve(selectedWindow, request, now, places, googleBudget);
        final Instant windowEnd = window != null ? window.latestEnd() : null;
        final Instant arrivalLimit = arrivalLimit(openEnded, window, resolution);
        var startPlan = googleBudget.timed("repositioning",
                () -> ExplorationStartPlanner.calculate(request, window, request.mode(), requestedDeparture, now, arrivalLimit,
                        (from, to, mode, time, arrival) -> feasibility.directRoute(from, to, mode, time)));
        ExplorationStartPlanner.requireReady(startPlan);
        final Instant departure = startPlan.explorationAt();
        if (ExploreRequestValidator.deviceCannotKnowStart(request, departure, now))
            fresh = false;
        if (!openEnded && resolution.next() != null && !resolution.next().requiredArrivalAt().isAfter(departure)) {
            warnings.add("The required arrival deadline has already passed; go to the commitment rather than exploring.");
            return new ExploreResponse(now, responses.expiration(now, request, fresh), request.location(), fresh, resolution.next(),
                    "ARRIVAL_DEADLINE_PASSED", "NOT_RUN", warnings, List.of(), List.of(), 0, resolution.destinationChoices(),
                    null, List.of(), null, request.journeyModes(), null);
        }
        long spare = spareMinutes(request, openEnded, departure, window, resolution);
        int searchRadius = openEnded ? radius * 2 : (int) Math.max(300, Math.min(radius * 2, spare * 60 / 3));
        int widerRadius = widerRadius(request, openEnded, searchRadius, spare);
        var setup = new SearchSetup(tripId, now, deadline, rec, request, fresh, window, resolution, openEnded, startPlan, departure,
                warnings, searchRadius, widerRadius, continuation, schedule.revision(), commitmentContext.timeZoneClarifications(),
                supplied);
        var progress = new SearchProgress(setup);
        placeSearch.discoverFirstPool(setup, progress);
        placeSearch.searchPools(setup, progress);
        return responses.respond(setup, progress);
    }

    private ExploreRequest resolveOrigin(ExploreRequest input, RecommendationContext rec) {
        return OriginLocationResolver.resolve(input, places, googleBudget,
                origin -> {
                    rec.rememberArea(AreaDescription
                            .from(origin.city(), origin.country()));
                    rec.rememberStartName(origin.name());
                    rec.rememberStartNeighbourhood(origin.neighbourhood());
                    rec.rememberStartPlaceId(origin.id());
                });
    }

    private CommitmentResolver.Resolution resolveNextCommitment(ExploreRequest request,
            FreeTimeOpportunities.Opportunity selectedWindow, FreeTimeOpportunities.Snapshot snapshot,
            CommitmentContext selectedContext, Instant requestedDeparture, Instant deadline) {
        var resolution = googleBudget
                .timed("commitmentResolution",
                        () -> (request.workflow() == ExploreRequest.Workflow.OPEN_ENDED
                                || selectedWindow != null && selectedWindow.constrainingCommitment() == null
                                        ? new CommitmentResolver.Resolution(null,
                                                selectedWindow != null ? "WINDOW_WITHOUT_NEXT_COMMITMENT" : "OPEN_ENDED",
                                                List.of(), List.of())
                                        : commitments
                                                .resolveScheduled(
                                                        selectedWindow == null ? snapshot.commitments()
                                                                : snapshot.commitments().stream().filter(item -> item.id()
                                                                        .equals(selectedWindow.constrainingCommitment()
                                                                                .itineraryItemId()))
                                                                        .toList(),
                                                        selectedContext, requestedDeparture, deadline)));
        if (selectedWindow != null && selectedWindow.constrainingCommitment() != null && resolution.next() != null
                && resolution.next().startsAt() != null
                && !resolution.next().startsAt().equals(selectedWindow.constrainingCommitment().start()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Verified destination timezone changes this opportunity. Recalculate with its verified item-specific timezone.");
        return resolution;
    }

    private static List<String> searchWarnings(CommitmentResolver.Resolution resolution,
            FreeTimeOpportunities.Opportunity selectedWindow, boolean futureDevice, boolean openEnded, boolean fresh) {
        List<String> warnings = new ArrayList<>(resolution.warnings());
        if (selectedWindow != null)
            warnings.addAll(selectedWindow.reasons());
        if (selectedWindow != null && selectedWindow.constrainingCommitment() == null)
            warnings.add("This window ends at the trip-day boundary; no onward destination or commitment arrival is assumed.");
        if (futureDevice)
            warnings.add("Device location cannot establish your future departure position. Confirm a planned starting point.");
        warnings.add(openEnded
                ? "Open-ended discovery checks outbound travel and published hours, not schedule fit. No onward route, arrival deadline or "
                        + "visiting window is assumed."
                : "Feasible means a calculated schedule fit, not guaranteed entry, seating or admission availability.");
        warnings.add("Routing/opening facts are Google Maps estimates; refresh before acting. No location history is saved.");
        if (!fresh)
            warnings.add("Your location is stale or imprecise; results require a fresh location.");
        return warnings;
    }

    private static Instant arrivalLimit(boolean openEnded, FreeTimeOpportunities.Opportunity window,
            CommitmentResolver.Resolution resolution) {
        if (openEnded)
            return null;
        if (window == null)
            return resolution.next().requiredArrivalAt();
        if (resolution.next() == null)
            return window.latestEnd();
        return resolution.next().requiredArrivalAt().isBefore(window.latestEnd()) ? resolution.next().requiredArrivalAt()
                : window.latestEnd();
    }

    // Mode affects routes, not local admission.
    private static long spareMinutes(ExploreRequest request, boolean openEnded, Instant departure,
            FreeTimeOpportunities.Opportunity window, CommitmentResolver.Resolution resolution) {
        if (openEnded)
            return 0;
        Instant limit = window != null && window.constrainingCommitment() == null ? window.latestEnd()
                : resolution.next().requiredArrivalAt();
        return Math.max(0, Duration.between(departure, limit).toMinutes()
                - (request.minimumVisitMinutes() == null ? 0 : request.minimumVisitMinutes()));
    }

    private int widerRadius(ExploreRequest request, boolean openEnded, int searchRadius, long spare) {
        return switch (request.mode()) {
        case WALK -> searchRadius;
        case DRIVE -> openEnded ? radius * 5 : (int) Math.max(searchRadius, Math.min(radius * 5, spare * 350 / 3));
        case TRANSIT -> openEnded ? radius * 3 : (int) Math.max(searchRadius, Math.min(radius * 3, spare * 180 / 3));
        };
    }

}
