package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationNotes;
import java.time.Instant;
import java.util.List;
import java.util.Set;

public record ExploreResponse(Instant assessedAt, Instant expiresAt, LocationObservation location,
        boolean locationFresh, Commitment nextCommitment, String contextStatus, String rankingStatus,
        List<String> warnings, List<VisitFeasibility> feasible,
        List<VisitFeasibility> conditional, int excludedCount,
        List<PlaceDestination> destinationChoices, Discovery discovery,
        List<OpenEndedAssessment> openEnded, ExplorationStartPlanner.Plan explorationStart, ExploreRequest.JourneyModes journeyModes,
        RecommendationNotes recommendation) {
    private static final Set<String> RAN_OUT = Set.of("GOOGLE_CALL_BUDGET", "REQUEST_TIME_BUDGET");
    // With any other context status, nothing was searched.
    private static final Set<String> SEARCHED = Set.of("READY", "WINDOW_WITHOUT_NEXT_COMMITMENT", "OPEN_ENDED");

    public boolean routingUnavailable() {
        return FeasibilityEngine.routingUnavailable(contextStatus, openEnded, conditional);
    }

    public boolean arrivalDeadlinePassed() {
        return "ARRIVAL_DEADLINE_PASSED".equals(contextStatus);
    }

    public boolean skippedForNextPlan() {
        // A failed place lookup or a passed arrival time also skips the search, but neither means the plan's details are wrong.
        return !SEARCHED.contains(contextStatus) && !routingUnavailable() && !arrivalDeadlinePassed();
    }

    /** Finding nothing doesn't mean nothing fits. */
    public boolean searchCutShort() {
        return skippedForNextPlan() || routingUnavailable()
                || discovery != null && (RAN_OUT.contains(discovery.progressStatus()) || discovery.widerSearchMissed());
    }

    public boolean placesLeftUnchecked() {
        return discovery != null && "DEFERRED_CANDIDATES".equals(discovery.progressStatus());
    }

    public ExploreResponse withPlaces(List<VisitFeasibility> newFeasible, List<VisitFeasibility> newConditional) {
        return new ExploreResponse(assessedAt, expiresAt, location, locationFresh, nextCommitment, contextStatus, rankingStatus,
                warnings, newFeasible, newConditional, excludedCount, destinationChoices, discovery, openEnded, explorationStart,
                journeyModes, recommendation);
    }

    public record Discovery(int radiusMeters, int discovered, List<String> evaluatedPlaceIds, int remaining, boolean widerSearchAvailable,
            int widerRadiusMeters, List<CandidateDecision> decisions, ExploreRequest.Continuation continuation, String progressStatus,
            GoogleRequestBudget.Usage usage, @JsonIgnore boolean widerSearchMissed) {}

    public record CandidateDecision(String id, String name, String primaryType, double selectionScore, String stage, List<String> reasons,
            List<String> types) {}
}
