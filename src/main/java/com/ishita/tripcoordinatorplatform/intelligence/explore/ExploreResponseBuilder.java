package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.explore.PlaceSearch.SearchProgress;
import com.ishita.tripcoordinatorplatform.intelligence.explore.PlaceSearch.SearchSetup;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility.Status;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.EvaluationOrder;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.PlaceTrail;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationContext;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationService;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Turns the finished search state into the response: ranking, paging, warnings and the place trail. */
@Profile("!document-worker")
@Service
public class ExploreResponseBuilder {
    private static final Logger LOG = LoggerFactory.getLogger(ExploreResponseBuilder.class);
    /** Matches the request check's limit of 40. */
    private static final int MAX_PENDING_IDS = 40;
    private static final Set<String> USABLE_STAGES = Set.of("SUITABLE", "VERIFY_DETAILS", "FEASIBLE", "CONDITIONAL");
    private final GoogleRequestBudget googleBudget;
    private final GroundedExploreRanker ranker;
    private final RecommendationService recommendations;
    private final EvaluationOrder evaluationOrder;
    private final ExploreLookups lookups;
    private final int locationMaxAge;

    public ExploreResponseBuilder(GoogleRequestBudget googleBudget, GroundedExploreRanker ranker,
            RecommendationService recommendations, EvaluationOrder evaluationOrder, ExploreLookups lookups,
            @Value("${app.explore.location-max-age-seconds:300}") int locationMaxAge) {
        this.googleBudget = googleBudget;
        this.ranker = ranker;
        this.recommendations = recommendations;
        this.evaluationOrder = evaluationOrder;
        this.lookups = lookups;
        this.locationMaxAge = locationMaxAge;
    }

    private String wishesFor(Long tripId, RecommendationContext rec) {
        String notes = lookups.travellerNotes(tripId);
        String saved = recommendations.savedPreferencesLine(rec);
        if (notes == null || notes.isBlank()) return saved;
        return saved == null ? notes : notes + "\n" + saved;
    }

    private GroundedExploreRanker.Ranking rankWithNotes(List<VisitFeasibility> places, ExploreRequest request, Long tripId,
            RecommendationContext rec) {
        String wishes = wishesFor(tripId, rec);
        var preference = request.effectivePreference();
        var ranking = wishes == null ? ranker.rank(places, preference)
                : ranker.rank(places, preference, wishes, rec.foundByNotesSearches(), rec.preferences().pace());
        var ordered = evaluationOrder.cuisineFoodFirst(rec, ranking.ordered(), VisitFeasibility::place);
        return new GroundedExploreRanker.Ranking(ordered, ranking.status(), ranking.notes(), ranking.leftOut());
    }

    private GroundedExploreRanker.OpenRanking rankOpenWithNotes(List<OpenEndedAssessment> places,
            ExploreRequest request, Long tripId) {
        String notes = lookups.travellerNotes(tripId);
        return notes == null ? ranker.rankOpenEnded(places, request.effectivePreference())
                : ranker.rankOpenEnded(places, request.effectivePreference(), notes);
    }

    ExploreResponse respond(SearchSetup setup, SearchProgress progress) {
        var request = setup.request();
        var ranking = googleBudget.timed("aiRanking", () -> rankWithNotes(progress.assessed, request, setup.tripId(), setup.rec()));
        if (ranking.status().equals("AI_UNAVAILABLE_DETERMINISTIC_ORDER"))
            setup.warnings().add("AI ranking is unavailable; deterministic relevance/reputation/diversity order is shown.");
        var next = setup.resolution().next();
        if (!setup.openEnded() && next != null && next.destination() == null)
            setup.warnings().add("The next commitment destination is unresolved. Select its actual meeting/entry coordinates.");
        var paging = paging(setup, progress);
        addPagingWarnings(setup, progress, paging);
        var openRanking = setup.openEnded()
                ? googleBudget.timed("aiRanking", () -> rankOpenWithNotes(progress.openAssessments, request, setup.tripId()))
                : null;
        checkScheduleUnchanged(setup);
        logPlaceTrail(setup.rec(), progress.decisions, setup.openEnded()
                ? openRanking.ordered().stream().map(assessment -> assessment.place().id()).collect(Collectors.toSet())
                : ranking.ordered().stream().map(assessment -> assessment.place().id()).collect(Collectors.toSet()),
                setup.openEnded() ? List.of() : ranking.leftOut());
        if (setup.openEnded())
            return openEndedResponse(setup, progress, paging, openRanking);
        return boundedResponse(setup, progress, paging, ranking);
    }

    private Paging paging(SearchSetup setup, SearchProgress progress) {
        var request = setup.request();
        var pending = pendingIds(progress.decisions, setup.rec(), progress.evaluated);
        int remaining = pending.size();
        boolean canWiden = !progress.widened && setup.widerRadius() > setup.searchRadius();
        String status = "GOOGLE_CALL_BUDGET".equals(progress.stopReason) ? "GOOGLE_CALL_BUDGET"
                : "REQUEST_TIME_BUDGET".equals(progress.stopReason) ? "REQUEST_TIME_BUDGET"
                        : remaining > 0 ? "DEFERRED_CANDIDATES"
                                : progress.checked == 0 || progress.assessed.isEmpty() && progress.openAssessments.isEmpty()
                                        ? (request.continuation() == null ? "NO_QUALIFYING_PLACES" : "NO_ADDITIONAL_QUALIFYING_PLACES")
                                        : "EVALUATED";
        var nextPage = new ExploreRequest.Continuation(
                pending.stream().limit(MAX_PENDING_IDS).toList(),
                progress.coverageRadius, progress.widened, setup.scheduleRevision(), request.windowContext(), request.journeyModes());
        return new Paging(remaining, canWiden, nextPage, status);
    }

    private void addPagingWarnings(SearchSetup setup, SearchProgress progress, Paging paging) {
        var request = setup.request();
        var warnings = setup.warnings();
        if ("GOOGLE_CALL_BUDGET".equals(progress.stopReason))
            warnings.add(googleBudget.stoppedMessage());
        if ("REQUEST_TIME_BUDGET".equals(progress.stopReason))
            warnings.add("The request time budget was reached. Remaining places are deferred, not verified options.");
        if (request.continuation() != null && progress.checked == 0)
            warnings.add(
                    "No additional qualifying places were evaluated. See candidate decisions for duplicate, relevance, route or budget "
                            + "exclusions.");
        if (paging.remaining() > 0)
            warnings.add(paging.remaining()
                    + " discovered places have not been evaluated. Explore more for additional choices; see candidate decisions for why "
                    + "each place was admitted or deferred.");
        if (paging.canWiden())
            warnings.add("A wider " + request.mode().name().toLowerCase()
                    + " search is available after the shared local candidates. Wider places still require full route verification.");
    }

    private void checkScheduleUnchanged(SearchSetup setup) {
        if (!googleBudget
                .timed("scheduleRevalidation",
                        () -> lookups.revalidateSchedule(setup.tripId(), setup.request(), setup.clarifications(), Instant.now()))
                .revision().equals(setup.scheduleRevision()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The itinerary changed while evaluating this opportunity. Refresh opportunities.");
    }

    private ExploreResponse.Discovery discovery(SearchSetup setup, SearchProgress progress, Paging paging) {
        return new ExploreResponse.Discovery(progress.coverageRadius, progress.discovered.size(), List.copyOf(progress.evaluated),
                paging.remaining(),
                paging.canWiden(), setup.widerRadius(), List.copyOf(progress.decisions), paging.nextPage(), paging.status(),
                googleBudget.usage());
    }

    private ExploreResponse openEndedResponse(SearchSetup setup, SearchProgress progress, Paging paging,
            GroundedExploreRanker.OpenRanking openRanking) {
        var request = setup.request();
        var warnings = setup.warnings();
        if (request.effectivePreference() == ExplorePreference.ANYTHING && !openRanking.ordered().isEmpty()
                && openRanking.ordered().stream().filter(assessment -> assessment.suitability() == OpenEndedAssessment.Suitability.SUITABLE)
                        .map(assessment -> ActivityRelevance.family(assessment.place())).distinct()
                        .count() < 2)
            warnings.add(
                    "Limited verified variety at this departure time. Other categories may be unverified, closed, unavailable or "
                            + "still unevaluated; no alternative experience is being invented.");
        if (openRanking.status().equals("AI_UNAVAILABLE_DETERMINISTIC_ORDER"))
            warnings.add("AI ranking is unavailable; deterministic relevance/reputation/diversity order is shown.");
        return new ExploreResponse(setup.now(), expiration(setup.now(), request, setup.fresh()), request.location(), setup.fresh(), null,
                "OPEN_ENDED", openRanking.status(), List.copyOf(warnings), List.of(), List.of(), progress.excluded, List.of(),
                discovery(setup, progress, paging), openRanking.ordered(), setup.startPlan(), request.journeyModes(),
                recommendations.notes(setup.rec(), openRanking.ordered().stream().map(OpenEndedAssessment::place).toList(),
                        Map.of(), List.of(), false));
    }

    private ExploreResponse boundedResponse(SearchSetup setup, SearchProgress progress, Paging paging,
            GroundedExploreRanker.Ranking ranking) {
        var request = setup.request();
        var resolution = setup.resolution();
        Instant expires = expiration(setup.now(), request, setup.fresh());
        Instant windowDeadline = setup.window() != null ? setup.window().latestEnd() : resolution.next().requiredArrivalAt();
        if (windowDeadline.isBefore(expires))
            expires = windowDeadline;
        return new ExploreResponse(setup.now(), expires, request.location(), setup.fresh(), resolution.next(), resolution.status(),
                ranking.status(), List.copyOf(setup.warnings()),
                ranking.ordered().stream().filter(assessment -> assessment.status() == Status.FEASIBLE).toList(),
                ranking.ordered().stream().filter(assessment -> assessment.status() == Status.CONDITIONAL).toList(), progress.excluded,
                resolution.destinationChoices(), discovery(setup, progress, paging), List.of(), setup.startPlan(), request.journeyModes(),
                recommendations.notes(setup.rec(), ranking.ordered().stream().map(VisitFeasibility::place).toList(),
                        ranking.notes(), ranking.leftOut(), "GROUNDED_AI_RANKING".equals(ranking.status())));
    }

    static List<String> pendingIds(List<ExploreResponse.CandidateDecision> decisions,
            RecommendationContext rec, Set<String> evaluated) {
        var pending = new LinkedHashSet<String>();
        decisions.stream().filter(decision -> decision.stage().equals("UNASSESSED")).forEach(decision -> pending.add(decision.id()));
        var decided = decisions.stream().map(ExploreResponse.CandidateDecision::id).collect(Collectors.toSet());
        rec.cutOff().stream().filter(id -> !decided.contains(id) && !evaluated.contains(id)).forEach(pending::add);
        return List.copyOf(pending);
    }

    private void logPlaceTrail(RecommendationContext rec,
            List<ExploreResponse.CandidateDecision> decisions, Set<String> shownIds, List<VisitFeasibility> leftOut) {
        var trail = rec.trail();
        if (trail.isEmpty()) return;
        for (var decision : decisions) {
            String where = "evaluation " + decision.stage() + (decision.reasons().isEmpty() ? "" : " " + decision.reasons());
            if (USABLE_STAGES.contains(decision.stage())) trail.reached(decision.id(), "kept (" + decision.stage() + ")");
            else trail.drop(decision.id(), decision.stage().equals("UNASSESSED")
                    ? PlaceTrail.Cause.EVALUATION_UNASSESSED
                    : PlaceTrail.Cause.OTHER, where);
        }
        leftOut.forEach(candidate -> trail.drop(candidate.place().id(), "notes clash"));
        decisions.stream().filter(decision -> USABLE_STAGES.contains(decision.stage()) && !shownIds.contains(decision.id()))
                .forEach(decision -> trail.drop(decision.id(), "not shown by the ranking (the screen also shows at most 3 of one kind)"));
        shownIds.forEach(trail::shown);
        trail.log(LOG);
    }

    ExploreResponse response(Instant now, ExploreRequest request, boolean fresh, CommitmentResolver.Resolution resolution,
            String ranking, List<String> warnings, List<VisitFeasibility> feasible, List<VisitFeasibility> conditional, int excluded) {
        return new ExploreResponse(now, expiration(now, request, fresh), request.location(), fresh, resolution.next(),
                resolution.status(), ranking, List.copyOf(warnings), feasible, conditional, excluded, resolution.destinationChoices(),
                null, List.of(), null, request.journeyModes(), null);
    }

    Instant expiration(Instant now, ExploreRequest request, boolean fresh) {
        Instant expires = now.plusSeconds(300);
        Instant observationExpires = request.location().observedAt().plusSeconds(locationMaxAge);
        return fresh && observationExpires.isBefore(expires) ? observationExpires : expires;
    }

    private record Paging(int remaining, boolean canWiden, ExploreRequest.Continuation nextPage, String status) {}
}
