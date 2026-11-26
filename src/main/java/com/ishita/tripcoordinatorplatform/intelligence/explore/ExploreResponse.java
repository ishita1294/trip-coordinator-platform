package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationNotes;
import java.time.Instant;
import java.util.List;

public record ExploreResponse(Instant assessedAt, Instant expiresAt, LocationObservation location,
        boolean locationFresh, Commitment nextCommitment, String contextStatus, String rankingStatus,
        List<String> warnings, List<VisitFeasibility> feasible,
        List<VisitFeasibility> conditional, int excludedCount,
        List<PlaceDestination> destinationChoices, Discovery discovery,
        List<OpenEndedAssessment> openEnded, ExplorationStartPlanner.Plan explorationStart, ExploreRequest.JourneyModes journeyModes,
        RecommendationNotes recommendation) {
    // Temporary: the old ExploreService still builds responses these ways. Removed with it.
    public ExploreResponse(Instant assessedAt, Instant expiresAt, LocationObservation location, boolean locationFresh,
            Commitment nextCommitment, String contextStatus, String rankingStatus, List<String> warnings,
        List<VisitFeasibility> feasible, List<VisitFeasibility> conditional, int excludedCount,
            List<PlaceDestination> destinationChoices) {
        this(assessedAt, expiresAt, location, locationFresh, nextCommitment, contextStatus, rankingStatus, warnings, feasible, conditional,
                excludedCount, destinationChoices, null);
    }

    public ExploreResponse(Instant assessedAt, Instant expiresAt, LocationObservation location, boolean locationFresh,
            Commitment nextCommitment, String contextStatus, String rankingStatus, List<String> warnings,
        List<VisitFeasibility> feasible, List<VisitFeasibility> conditional, int excludedCount,
            List<PlaceDestination> destinationChoices,
            Discovery discovery) {
        this(assessedAt, expiresAt, location, locationFresh, nextCommitment, contextStatus, rankingStatus, warnings, feasible, conditional,
                excludedCount, destinationChoices, discovery, List.of());
    }

    public ExploreResponse(Instant assessedAt, Instant expiresAt, LocationObservation location, boolean locationFresh,
            Commitment nextCommitment, String contextStatus, String rankingStatus, List<String> warnings,
        List<VisitFeasibility> feasible, List<VisitFeasibility> conditional, int excludedCount,
            List<PlaceDestination> destinationChoices,
            Discovery discovery, List<OpenEndedAssessment> openEnded) {
        this(assessedAt, expiresAt, location, locationFresh, nextCommitment, contextStatus, rankingStatus, warnings, feasible, conditional,
                excludedCount, destinationChoices, discovery, openEnded, null, null, null);
    }

    public ExploreResponse withModes(ExploreRequest.JourneyModes modes) {
        return new ExploreResponse(assessedAt, expiresAt, location, locationFresh, nextCommitment, contextStatus, rankingStatus,
                warnings, feasible, conditional, excludedCount, destinationChoices, discovery, openEnded, explorationStart, modes,
                recommendation);
    }

    public ExploreResponse withStart(ExplorationStartPlanner.Plan plan) {
        return new ExploreResponse(assessedAt, expiresAt, location, locationFresh, nextCommitment, contextStatus, rankingStatus,
                warnings, feasible, conditional, excludedCount, destinationChoices, discovery, openEnded, plan, journeyModes,
                recommendation);
    }

    public record Discovery(int radiusMeters, int discovered, List<String> evaluatedPlaceIds, int remaining, boolean widerSearchAvailable,
            int widerRadiusMeters, List<CandidateDecision> decisions, ExploreRequest.Continuation continuation, String progressStatus,
            GoogleRequestBudget.Usage usage) {}

    public record CandidateDecision(String id, String name, String primaryType, double selectionScore, String stage, List<String> reasons,
            List<String> types) {}
}
