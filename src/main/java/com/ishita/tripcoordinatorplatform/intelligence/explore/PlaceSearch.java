package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.ActivityRelevance;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility.Reason;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility.Status;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.CandidatePool;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.EvaluationOrder;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.PreferenceSearch;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationContext;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationService;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.SearchPurpose;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** The place search loop: finding places, checking them in batches against the window, and the rules for when enough fit. */
@Profile("!document-worker")
@Service
public class PlaceSearch {
    private static final Logger LOG = LoggerFactory.getLogger(PlaceSearch.class);
    // TODO: scale the number of checked places with the window length.
    /** Stop once this many places fit. Each extra check costs one to three Google route calls. */
    static final int DESIRED_FIT_COUNT = 8;
    static final int DESIRED_KINDS = 3;
    static final int OPEN_ENDED_DESIRED_COUNT = 4;
    private static final int ONE_ROUND = 3;
    private static final int MAX_INITIAL_CHECKS = 12;
    /** Caps extra checks for missing kinds, so a one-kind pool (all cafes) is not checked to the end. */
    static final int MAX_CHECKS_FOR_MISSING_KINDS = 4;
    static final int MAX_CHECKS_FOR_NOTES_SEARCHES = 4;

    private final PlacesProvider places;
    private final FeasibilityEngine feasibility;
    private final GoogleRequestBudget googleBudget;
    private final RecommendationService recommendations;
    private final PreferenceSearch preferenceSearch;
    private final CandidatePool candidatePool;
    private final EvaluationOrder evaluationOrder;
    private final ExploreLookups lookups;
    private final int initialEvaluationCount;

    public PlaceSearch(PlacesProvider places, FeasibilityEngine feasibility, GoogleRequestBudget googleBudget,
            RecommendationService recommendations, PreferenceSearch preferenceSearch, CandidatePool candidatePool,
            EvaluationOrder evaluationOrder, ExploreLookups lookups,
            @Value("${app.explore.initial-evaluation-count:" + DESIRED_FIT_COUNT + "}") int initialEvaluationCount) {
        this.places = places;
        this.feasibility = feasibility;
        this.googleBudget = googleBudget;
        this.recommendations = recommendations;
        this.preferenceSearch = preferenceSearch;
        this.candidatePool = candidatePool;
        this.evaluationOrder = evaluationOrder;
        this.lookups = lookups;
        this.initialEvaluationCount = initialEvaluationCount;
    }

    static boolean enoughFit(boolean isOpen, List<PlaceCandidate> fitting,
            Map<String, SearchPurpose> foundFor, Set<SearchPurpose> wishes) {
        if (isOpen) return fitting.size() >= OPEN_ENDED_DESIRED_COUNT;
        return PlaceKinds.shownCount(fitting, foundFor, wishes) >= DESIRED_FIT_COUNT
                && PlaceKinds.kindCount(fitting, foundFor) >= DESIRED_KINDS;
    }

    static boolean onlyKindsMissing(List<PlaceCandidate> fitting,
            Map<String, SearchPurpose> foundFor, Set<SearchPurpose> wishes) {
        return fitting.size() >= DESIRED_FIT_COUNT && !enoughFit(false, fitting, foundFor, wishes);
    }

    static int moreToCheck(boolean isOpen, List<PlaceCandidate> fitting,
            Map<String, SearchPurpose> foundFor, Set<SearchPurpose> wishes) {
        if (isOpen) return Math.max(1, OPEN_ENDED_DESIRED_COUNT - fitting.size());
        return Math.max(DESIRED_FIT_COUNT - PlaceKinds.shownCount(fitting, foundFor, wishes), ONE_ROUND);
    }

    public static int initialCountFor(int usual, int wishCount) {
        return wishCount == 0 ? usual : Math.min(MAX_INITIAL_CHECKS, Math.max(usual, 2 * wishCount));
    }

    private static List<PlaceCandidate> fittingPlaces(boolean isOpen,
            List<OpenEndedAssessment> openAssessments, List<VisitFeasibility> assessed) {
        return isOpen
                ? openAssessments.stream()
                    .filter(assessment -> assessment.suitability() == OpenEndedAssessment.Suitability.SUITABLE)
                    .map(OpenEndedAssessment::place).toList()
                : assessed.stream().filter(assessment -> assessment.status() == Status.FEASIBLE).map(VisitFeasibility::place).toList();
    }

    record SearchSetup(Long tripId, Instant now, Instant deadline, RecommendationContext rec, ExploreRequest request,
            boolean fresh, FreeTimeOpportunities.Opportunity window, CommitmentResolver.Resolution resolution, boolean openEnded,
            ExplorationStartPlanner.Plan startPlan, Instant departure, List<String> warnings, int searchRadius, int widerRadius,
            ExploreRequest.Continuation continuation, String scheduleRevision, Map<Long, String> clarifications,
            ExploreService.SuppliedSchedule supplied) {
        Instant windowEnd() {
            return window != null ? window.latestEnd() : null;
        }
    }

    static final class SearchProgress {
        final Set<String> evaluated;
        final List<VisitFeasibility> assessed = new ArrayList<>();
        final List<OpenEndedAssessment> openAssessments = new ArrayList<>();
        final List<ExploreResponse.CandidateDecision> decisions = new ArrayList<>();
        final Set<String> discovered = new LinkedHashSet<>();
        final Map<String, PlaceCandidate> facts = new HashMap<>();
        List<String> poolIds;
        boolean widened;
        int coverageRadius;
        int initialCount;
        int excluded, checked, kindSearchChecked, notesSearchChecked;
        boolean stopped;
        boolean widerSearchMissed;
        String stopReason;

        SearchProgress(SearchSetup setup) {
            var request = setup.request();
            var continuation = setup.continuation();
            evaluated = new LinkedHashSet<>(request.evaluatedPlaceIds() == null ? List.of() : request.evaluatedPlaceIds());
            widened = continuation != null && continuation.widened();
            coverageRadius = continuation == null ? setup.searchRadius() : continuation.radiusMeters();
        }
    }

    /** The next batch size and the order the still-unchecked places should be taken in. */
    private record BatchPlan(int count, boolean onlyKindsMissing, boolean onlyNotesMissing, List<String> order) {}

    private record Evaluation(String id, PlaceCandidate place, VisitFeasibility bounded, OpenEndedAssessment open, String problem) {}

    void discoverFirstPool(SearchSetup setup, SearchProgress progress) {
        var continuation = setup.continuation();
        if (continuation != null && !continuation.pendingPlaceIds().isEmpty()) {
            // Only IDs survive between requests; Google content is never cached.
            var found = discoverPlaces(setup, progress, "continuationDiscovery", progress.coverageRadius);
            var ids = new LinkedHashSet<>(continuation.pendingPlaceIds());
            found.forEach(place -> ids.add(place.id()));
            progress.poolIds = List.copyOf(ids);
        } else if (continuation != null && (progress.widened || setup.widerRadius() <= setup.searchRadius())) {
            progress.poolIds = List.of();
        } else {
            if (continuation != null) {
                progress.widened = true;
                progress.coverageRadius = setup.widerRadius();
            }
            var found = discoverPlaces(setup, progress, "discovery", progress.coverageRadius);
            progress.poolIds = found.stream().map(PlaceCandidate::id).toList();
        }
    }

    void searchPools(SearchSetup setup, SearchProgress progress) {
        progress.initialCount = initialCountFor(initialEvaluationCount, setup.rec().wishes().size());
        for (int pool = 0; pool < 2; pool++) {
            var eligible = eligibleIds(setup, progress);
            evaluateEligible(setup, progress, eligible);
            if (!searchWiderArea(setup, progress))
                break;
        }
    }

    private List<PlaceCandidate> discoverPlaces(SearchSetup setup, SearchProgress progress, String step, int radiusMeters) {
        var found = googleBudget.timed(step, () -> discover(setup, radiusMeters));
        found.forEach(place -> progress.facts.put(place.id(), place));
        return found;
    }

    private List<String> eligibleIds(SearchSetup setup, SearchProgress progress) {
        var request = setup.request();
        var eligible = new ArrayList<String>();
        for (String id : progress.poolIds) {
            if (!progress.discovered.add(id))
                continue;
            var place = progress.facts.get(id);
            if (progress.evaluated.contains(id)) {
                progress.decisions.add(decision(id, place, request, "PREVIOUSLY_EVALUATED", List.of()));
            } else if (place != null && !CandidateSelection.relevant(place, request.effectivePreference(), request.intent())) {
                progress.decisions.add(decision(id, place, request, "IRRELEVANT",
                        List.of(CandidateSelection.rejection(place, request.effectivePreference(), request.intent()))));
            } else
                eligible.add(id);
        }
        return evaluationOrder.wishRoundRobin(setup.rec(), eligible);
    }

    private void evaluateEligible(SearchSetup setup, SearchProgress progress, List<String> eligible) {
        List<String> pending = eligible;
        while (!pending.isEmpty()) {
            var plan = planBatch(setup, progress, pending);
            pending = plan.order();
            if (stopIfDone(setup, progress, plan))
                break;
            var batch = List.copyOf(pending.subList(0, plan.count()));
            var results = googleBudget.timed("candidateEvaluation",
                    () -> googleBudget.parallel(batch, id -> evaluateOne(setup, progress, id)));
            for (var result : results)
                recordResult(setup, progress, result);
            pending = pending.subList(batch.size(), pending.size());
            afterBatch(setup, progress, plan, batch.size(), pending);
        }
        for (String id : pending) {
            progress.decisions.add(decision(id, progress.facts.get(id), setup.request(), "UNASSESSED", List.of(progress.stopReason)));
        }
    }

    private BatchPlan planBatch(SearchSetup setup, SearchProgress progress, List<String> pending) {
        boolean isOpen = setup.openEnded();
        var rec = setup.rec();
        var fitting = fittingPlaces(isOpen, progress.openAssessments, progress.assessed);
        var foundFor = rec.foundForPurposes();
        var wishes = new HashSet<>(rec.wishes());
        int routeCalls = isOpen ? 1 : routeCallsPerCandidate(setup.request().effectiveOnwardMode(setup.request().mode()));
        int worstCase = routeCalls + (pending.stream().anyMatch(id -> !progress.facts.containsKey(id)) ? 1 : 0);
        int count = Math.min(pending.size(), googleBudget.remaining() / worstCase);
        boolean initialRound = progress.checked < progress.initialCount;
        if (initialRound)
            count = Math.min(count, progress.initialCount - progress.checked);
        else
            count = Math.min(count, moreToCheck(isOpen, fitting, foundFor, wishes));
        boolean onlyKindsMissing = !isOpen && !initialRound && onlyKindsMissing(fitting, foundFor, wishes);
        if (onlyKindsMissing)
            count = Math.min(count, MAX_CHECKS_FOR_MISSING_KINDS - progress.kindSearchChecked);
        boolean onlyNotesMissing = !initialRound && !onlyKindsMissing && enoughFit(isOpen, fitting, foundFor, wishes)
                && evaluationOrder.notesSearchWaiting(rec, fitting, pending);
        var order = pending;
        if (onlyNotesMissing) {
            count = Math.min(count, MAX_CHECKS_FOR_NOTES_SEARCHES - progress.notesSearchChecked);
            order = evaluationOrder.waitingFirst(rec, fitting, List.copyOf(pending));
        }
        return new BatchPlan(count, onlyKindsMissing, onlyNotesMissing, order);
    }

    private boolean stopIfDone(SearchSetup setup, SearchProgress progress, BatchPlan plan) {
        boolean outOfTime = !Instant.now().isBefore(setup.deadline());
        if (progress.stopped || plan.count() == 0 || outOfTime) {
            if (!progress.stopped)
                progress.stopReason = stopReason(progress, plan, outOfTime);
            progress.stopped = true;
            return true;
        }
        return false;
    }

    private static String stopReason(SearchProgress progress, BatchPlan plan, boolean outOfTime) {
        if (outOfTime)
            return "REQUEST_TIME_BUDGET";
        if (plan.onlyKindsMissing() && progress.kindSearchChecked >= MAX_CHECKS_FOR_MISSING_KINDS)
            return "KIND_SEARCH_LIMIT";
        if (plan.onlyNotesMissing() && progress.notesSearchChecked >= MAX_CHECKS_FOR_NOTES_SEARCHES)
            return "INITIAL_OPTIONS_SUFFICIENT";
        return "GOOGLE_CALL_BUDGET";
    }

    private Evaluation evaluateOne(SearchSetup setup, SearchProgress progress, String id) {
        var request = setup.request();
        var continuation = setup.continuation();
        var place = progress.facts.get(id);
        try {
            if (place == null)
                place = places.candidate(id);
            if (place == null || !CandidateSelection.relevant(place, request.effectivePreference(), request.intent()))
                return new Evaluation(id, place, null, null, place == null ? "ACTIVITY_RELEVANCE_UNVERIFIED"
                        : CandidateSelection.rejection(place, request.effectivePreference(), request.intent()));
            if (continuation != null && request.location().coordinates()
                    .distanceMetersTo(place.coordinates()) > continuation.radiusMeters())
                return new Evaluation(id, place, null, null, "OUTSIDE_DISCOVERY_COVERAGE");
            if (setup.openEnded())
                return new Evaluation(id, place, null, feasibility.assessOpenEnded(place, request.location(), setup.fresh(),
                        request.mode(), request.minimumVisitMinutes(), setup.departure(), setup.deadline(), setup.windowEnd()), null);
            return new Evaluation(id, place, assessBounded(setup, place), null, null);
        } catch (ProviderUnavailableException failure) {
            return new Evaluation(id, place, null, null, "PLACE_FACTS_UNAVAILABLE");
        }
    }

    private VisitFeasibility assessBounded(SearchSetup setup, PlaceCandidate place) {
        var request = setup.request();
        var nextCommitment = setup.resolution().next();
        return nextCommitment == null
                ? feasibility.assessWithoutNextCommitment(place, request.location(), setup.fresh(),
                        request.mode(), request.minimumVisitMinutes(), setup.departure(),
                        setup.window().latestEnd(), setup.deadline())
                : feasibility.assess(place, request.location(), setup.fresh(), request.mode(),
                        request.effectiveOnwardMode(request.mode()), nextCommitment,
                        request.minimumVisitMinutes(), setup.departure(), setup.deadline(), setup.windowEnd());
    }

    private void recordResult(SearchSetup setup, SearchProgress progress, Evaluation result) {
        var request = setup.request();
        var rec = setup.rec();
        var place = result.place();
        if (result.problem() != null) {
            progress.decisions.add(decision(result.id(), place, request,
                    result.problem().equals("PLACE_FACTS_UNAVAILABLE") ? "UNASSESSED" : "IRRELEVANT",
                    List.of(result.problem())));
            return;
        }
        progress.evaluated.add(result.id());
        progress.checked++;
        var outbound = setup.openEnded() ? result.open().outbound() : result.bounded().outbound();
        if (recommendations.breaksTravelLimits(rec, outbound)) {
            rec.rememberBeyondLimit(place, outbound);
            progress.decisions.add(decision(result.id(), place, request, "FILTERED_BY_PREFERENCES", List.of("TRAVEL_LIMITS")));
            progress.excluded++;
            return;
        }
        if (setup.openEnded())
            recordOpenEnded(setup, progress, result);
        else
            recordBounded(setup, progress, result);
    }

    private void recordOpenEnded(SearchSetup setup, SearchProgress progress, Evaluation result) {
        var assessment = result.open();
        progress.decisions.add(decision(result.id(), result.place(), setup.request(), assessment.suitability().name(),
                assessment.reasons().stream().map(Reason::code).toList()));
        if (assessment.suitability() == OpenEndedAssessment.Suitability.UNAVAILABLE)
            progress.excluded++;
        else
            progress.openAssessments.add(assessment);
    }

    private void recordBounded(SearchSetup setup, SearchProgress progress, Evaluation result) {
        var window = setup.window();
        var assessment = result.bounded();
        if (window != null && window.status().equals("ESTIMATED_AVAILABILITY")
                && assessment.status() != Status.INFEASIBLE) {
            var reasons = new ArrayList<>(assessment.reasons());
            reasons.add(new Reason("EXPECTED_END_UNVERIFIED",
                    "This plan depends on your expected activity end, not confirmed completion."));
            assessment = new VisitFeasibility(assessment.place(), Status.CONDITIONAL, assessment.visitStartsAt(),
                    assessment.visitEndsAt(), assessment.availableVisitMinutes(), assessment.outbound(),
                    assessment.returnPlan(), List.copyOf(reasons), assessment.explanation(),
                    assessment.explanationKind());
        }
        progress.decisions.add(decision(result.id(), result.place(), setup.request(), assessment.status().name(),
                assessment.reasons().stream().map(Reason::code).toList()));
        if (assessment.status() == Status.INFEASIBLE)
            progress.excluded++;
        else
            progress.assessed.add(assessment);
    }

    private void afterBatch(SearchSetup setup, SearchProgress progress, BatchPlan plan, int batchSize, List<String> remainingIds) {
        var rec = setup.rec();
        if (plan.onlyKindsMissing())
            progress.kindSearchChecked += batchSize;
        if (plan.onlyNotesMissing())
            progress.notesSearchChecked += batchSize;
        var fitNow = fittingPlaces(setup.openEnded(), progress.openAssessments, progress.assessed);
        boolean wishesDone = progress.notesSearchChecked >= MAX_CHECKS_FOR_NOTES_SEARCHES
                || !evaluationOrder.notesSearchWaiting(rec, fitNow, remainingIds);
        boolean enough = enoughFit(setup.openEnded(), fitNow, rec.foundForPurposes(), new HashSet<>(rec.wishes()));
        if (progress.checked >= Math.max(1, progress.initialCount) && enough && wishesDone) {
            progress.stopped = true;
            progress.stopReason = "INITIAL_OPTIONS_SUFFICIENT";
        }
    }

    private boolean searchWiderArea(SearchSetup setup, SearchProgress progress) {
        if (progress.widened || progress.stopped || setup.widerRadius() <= setup.searchRadius())
            return false;
        if (googleBudget.remaining() < 6 || !Instant.now().isBefore(setup.deadline())) {
            progress.widerSearchMissed = true;
            return false;
        }
        try {
            var found = discoverPlaces(setup, progress, "widerDiscovery", setup.widerRadius());
            progress.poolIds = found.stream().map(PlaceCandidate::id).toList();
            progress.widened = true;
            progress.coverageRadius = setup.widerRadius();
            return true;
        } catch (ProviderUnavailableException failure) {
            // The provider's wording is for the log only.
            LOG.warn("Wider place discovery failed (radius {} m, code {}): {}", setup.widerRadius(), failure.code(),
                    failure.getMessage());
            setup.warnings().add("Couldn't search a wider area right now — please try again in a minute.");
            progress.widerSearchMissed = true;
            return false;
        }
    }

    private List<PlaceCandidate> discover(SearchSetup setup, int configuredRadius) {
        var request = setup.request();
        var rec = setup.rec();
        var origin = request.location().coordinates();
        rec.trail().searchContext(setup.departure(), setup.windowEnd(), rec.preferences().interests());
        int radiusMeters = recommendations.searchRadiusFor(rec, request.mode(), configuredRadius);
        List<PlaceCandidate> pool = new ArrayList<>();
        boolean extras = rec.preferencesUsed() && googleBudget.remaining() >= 7;
        var ideas = extras ? googleBudget.timed("aiSearchIdeas",
                () -> preferenceSearch.searchIdeas(rec, lookups.travellerNotes(setup.tripId()), setup.tripId(), request.userId())) : null;
        boolean baseForWishes = extras && request.effectivePreference() == ExplorePreference.ANYTHING && request.intent() == null
                && !ideas.ideas().isEmpty();
        if (!baseForWishes)
            pool.addAll(PreferenceSearch.traceNearby(rec,
                    "base nearby " + request.effectivePreference(), request.effectivePreference().name(),
                    () -> places.nearby(origin, request.effectivePreference(), request.intent(), radiusMeters, 20)));
        if (extras) {
            pool.addAll(googleBudget.timed("preferenceSearches", () -> preferenceSearch.extraPlaces(rec, places, origin,
                    request.effectivePreference(), radiusMeters, lookups.travellerNotes(setup.tripId()), ideas, baseForWishes)));
            pool.replaceAll(place -> rec.searchedForSights(place.id()) ? place.withSearchedForSights() : place);
        }
        if (request.intent() == ExploreIntent.LOCAL_MARKETS) {
            setup.warnings().add(
                    "Google may not classify every traditional bazaar. Only explicit, non-conflicting market evidence is admitted; All "
                            + "shopping provides broader browsing without claiming every shop is a market.");
        }
        if (request.effectivePreference() == ExplorePreference.ANYTHING && request.intent() == null && !baseForWishes)
            diversify(pool, rec, origin, radiusMeters, setup.warnings());
        pool = new ArrayList<>(candidatePool.dropTooFarToWalk(rec, origin, pool, request.mode()));
        pool = new ArrayList<>(candidatePool.dropAreaOfTheStart(rec, pool));
        if (setup.windowEnd() != null)
            pool = new ArrayList<>(candidatePool.dropClosedForWholeWindow(rec, pool, setup.departure(), setup.windowEnd()));
        var ordered = CandidateSelection.order(pool, origin, setup.departure());
        var shaped = candidatePool.shape(rec, ordered, place -> CandidateSelection.score(place, origin));
        // Places already shown must not use up the pool again.
        var already = request.evaluatedPlaceIds() == null ? Set.<String>of() : new HashSet<>(request.evaluatedPlaceIds());
        return candidatePool.cutPool(rec, shaped.stream().filter(place -> !already.contains(place.id())).toList(), 20);
    }

    /** Adds a search for other kinds of activity when the places found so far are all of one or two kinds. */
    private void diversify(List<PlaceCandidate> pool, RecommendationContext rec, Coordinates origin, int radiusMeters,
            List<String> warnings) {
        var relevant = pool.stream().filter(place -> CandidateSelection.relevant(place, ExplorePreference.ANYTHING, null)).toList();
        var families = relevant.stream().collect(Collectors.groupingBy(ActivityRelevance::family, Collectors.counting()));
        boolean narrow = families.size() < 3 || families.values().stream().anyMatch(count -> count > relevant.size() * .65);
        if (!narrow)
            return;
        if (googleBudget.remaining() < 7) {
            warnings.add("Discovery has limited category coverage; the remaining Google allowance cannot safely support another "
                    + "category lookup and route assessment.");
            return;
        }
        var represented = relevant.stream()
                .filter(place -> !ActivityRelevance.family(place).equals("SPIRITUAL_HERITAGE"))
                .flatMap(place -> place.interests().stream()).collect(Collectors.toSet());
        try {
            pool.addAll(googleBudget.timed("diversification",
                    () -> PreferenceSearch.traceNearby(rec, "extra variety nearby", "extra variety",
                            () -> places.nearbyAdditionalActivities(origin, radiusMeters, 20, represented))));
        } catch (ProviderUnavailableException failure) {
            LOG.warn("Additional activity-category discovery failed (radius {} m, code {}): {}", radiusMeters,
                    failure.code(), failure.getMessage());
            warnings.add("Additional activity-category discovery is incomplete because places couldn't be looked up "
                    + "right now. The returned pool may have limited variety.");
        }
    }

    private ExploreResponse.CandidateDecision decision(String id, PlaceCandidate place, ExploreRequest request, String stage,
            List<String> reasons) {
        var evidence = new ArrayList<>(reasons);
        if (place != null && CandidateSelection.rejection(place, request.effectivePreference(), request.intent()) == null)
            evidence.add("PROVIDER_ACTIVITY_EVIDENCE_" + ActivityRelevance.family(place));
        return new ExploreResponse.CandidateDecision(id, place == null ? id : place.name(), place == null ? null : place.primaryType(),
                place == null ? 0 : CandidateSelection.score(place, request.location().coordinates()), stage, List.copyOf(evidence),
                place == null ? List.of() : place.types());
    }

    /** Most route calls one candidate can need: 2 on foot, 3 by transit, 5 by car. */
    private static int routeCallsPerCandidate(TravelMode mode) {
        return switch (mode) {
        case WALK -> 2;
        case TRANSIT -> 3;
        case DRIVE -> 5;
        };
    }
}
