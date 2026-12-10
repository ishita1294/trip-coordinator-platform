package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.service.AssistantExploreSearch;
import com.ishita.tripcoordinatorplatform.service.CodedStatusException;
import com.ishita.tripcoordinatorplatform.service.GroupExploreService;
import jakarta.validation.Valid;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.server.ResponseStatusException;
import com.ishita.tripcoordinatorplatform.intelligence.explore.*;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.converter.HttpMessageNotReadableException;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
@RequestMapping("/trips/{tripId}/explore")
public class ExploreController {
    private static final Logger log = LoggerFactory.getLogger(ExploreController.class);
    private final CurrentUser currentUser;
    private final TripAccessService access;
    private Long authorize(Long tripId, Long travelerId) {
        long started = System.nanoTime();
        Long actorId = currentUser.require().getId();
        long actorResolved = System.nanoTime();
        try {
            access.requireMembership(tripId, actorId);
            if (!actorId.equals(travelerId))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Explore only plans your own free time");
            return actorId;
        } finally {
            // No actor IDs, JWTs or trip/location content. Includes denied membership checks.
            log.info("EXPLORE authorization: actorResolutionMillis={}, membershipMillis={}",
                    (actorResolved-started)/1_000_000, (System.nanoTime()-actorResolved)/1_000_000);
        }
    }
    private final ExploreService explore;
    private final ExploreLookups lookups;
    private final FreeTimeOpportunities opportunities;
    private final ExploreScenarios scenarios;
    private final AssistantExploreSearch assistantSearch;
    private final ExploreRestPlanning restPlanning;
    private final ExplorePlanService plans;
    private final GroupExploreService groupExplore;
    public ExploreController(ExploreService explore, ExploreLookups lookups, FreeTimeOpportunities opportunities,
            ExploreScenarios scenarios, AssistantExploreSearch assistantSearch, ExploreRestPlanning restPlanning,
            ExplorePlanService plans, GroupExploreService groupExplore, CurrentUser currentUser, TripAccessService access) {
        this.currentUser = currentUser;
        this.access = access;
        this.explore = explore;
        this.lookups = lookups;
        this.opportunities = opportunities;
        this.scenarios = scenarios;
        this.assistantSearch = assistantSearch;
        this.restPlanning = restPlanning;
        this.plans = plans;
        this.groupExplore = groupExplore;
    }
    @PostMapping("/assistant-plan-context")
    public ResponseEntity<ExploreRequest> assistantPlanContext(@PathVariable Long tripId, @RequestParam String windowId,
            @RequestParam(required = false) String startAt, @RequestParam(required = false) String startPlaceId) {
        Long actor = currentUser.require().getId();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(assistantSearch.planContext(tripId, actor, windowId, startAt, startPlaceId));
    }
    // Preview performs checks only. The separate Add endpoint requires explicit approval and rechecks them.
    @PostMapping("/plan/preview")
    public ResponseEntity<ExplorePlanService.Preview> planPreview(@PathVariable Long tripId,
            @RequestBody ExplorePlanService.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(plans.preview(tripId,
                authorize(tripId,request.context()==null?null:request.context().userId()),request));
    }
    @PostMapping("/plan/apply")
    public ResponseEntity<ExplorePlanService.Added> applyPlan(@PathVariable Long tripId,@RequestBody ExplorePlanService.Apply request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(plans.apply(tripId,
                authorize(tripId,request.plan()==null||request.plan().context()==null?null:request.plan().context().userId()),request));
    }
    @PostMapping("/rest-plan")
    public ResponseEntity<ExploreRestPlanning.Result> restPlan(@PathVariable Long tripId,
            @RequestBody ExploreRestPlanning.Request request) {
        var actor = authorize(tripId, request.context() == null ? null : request.context().userId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(restPlanning.assess(tripId, request, actor));
    }
    public record OpportunityRequest(Long userId, Map<Long,String> timeZoneClarifications, Map<Long,Instant> completedAt,
            Map<Long,Instant> expectedEnds) {}
    @PostMapping("/bootstrap")
    public ResponseEntity<ExploreLookups.Bootstrap> bootstrap(@PathVariable Long tripId, @RequestBody OpportunityRequest request) {
        authorize(tripId, request.userId());
        var zones = request.timeZoneClarifications() == null ? Map.<Long, String>of() : request.timeZoneClarifications();
        var completed = request.completedAt() == null ? Map.<Long, Instant>of() : request.completedAt();
        var bootstrap = request.expectedEnds() == null || request.expectedEnds().isEmpty()
                ? lookups.bootstrap(tripId, request.userId(), zones, completed)
                : lookups.bootstrap(tripId, request.userId(), zones, completed, request.expectedEnds());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bootstrap);
    }
    @GetMapping("/opportunities")
    public ResponseEntity<FreeTimeOpportunities.Schedule> opportunities(@PathVariable Long tripId, @RequestParam Long userId) {
        authorize(tripId, userId);
        var schedule = opportunities.read(tripId, userId, Map.of(), Instant.now());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(schedule);
    }
    @PostMapping("/opportunities")
    public ResponseEntity<FreeTimeOpportunities.Schedule> clarify(@PathVariable Long tripId, @RequestBody OpportunityRequest request) {
        authorize(tripId, request.userId());
        var zones = request.timeZoneClarifications() == null ? Map.<Long, String>of() : request.timeZoneClarifications();
        var completed = request.completedAt() == null ? Map.<Long, Instant>of() : request.completedAt();
        var schedule = request.expectedEnds() == null || request.expectedEnds().isEmpty()
                ? opportunities.read(tripId, request.userId(), zones, completed, Instant.now())
                : opportunities.read(tripId, request.userId(), zones, completed, request.expectedEnds(), Instant.now());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(schedule);
    }
    @PostMapping("/scenarios")
    public ResponseEntity<ExploreScenarios.Response> scenarios(@PathVariable Long tripId, @RequestBody ExploreScenarios.Request request) {
        var actor = authorize(tripId, request.context() == null ? null : request.context().userId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scenarios.compare(tripId, request, actor));
    }

    public record ContextConfirmation(Long userId, CommitmentContext.Selection selection, Map<Long,String> timeZoneClarifications) {}
    @PostMapping("/context")
    public ResponseEntity<CommitmentResolver.Resolution> confirmContext(@PathVariable Long tripId,
            @RequestBody ContextConfirmation request) {
        Long actor = authorize(tripId, request.userId());
        if (request.selection() == null) throw new IllegalArgumentException("Select the commitment to confirm.");
        var zones = request.timeZoneClarifications() == null ? Map.<Long, String>of() : request.timeZoneClarifications();
        var context = lookups.context(tripId, request.userId(), request.selection().itineraryItemId(), actor, request.selection(), zones);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(context);
    }
    @GetMapping("/context")
    public ResponseEntity<CommitmentResolver.Resolution> context(@PathVariable Long tripId, @RequestParam Long userId,
            @RequestParam(required = false) Long itineraryItemId, @RequestParam(required = false) String meetingPointQuery) {
        Long actor = authorize(tripId,userId);
        var context = meetingPointQuery == null ? lookups.context(tripId, userId, itineraryItemId, actor)
                : lookups.meetingPoints(tripId, userId, itineraryItemId, meetingPointQuery, actor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(context);
    }
    @PostMapping("/window-preview")
    public ResponseEntity<ExploreLookups.WindowPreview> windowPreview(@PathVariable Long tripId,
            @RequestBody ExploreRequest request) {
        var actor = authorize(tripId, request.userId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(lookups.windowPreview(tripId, request, actor));
    }
    @GetMapping("/origins")
    public ResponseEntity<List<PlaceDestination>> origins(@PathVariable Long tripId, @RequestParam Long userId,
            @RequestParam String query,
            @RequestParam(required=false) Double biasLatitude, @RequestParam(required=false) Double biasLongitude,
            @RequestParam(required=false) Long originItemId, @RequestParam(required=false) Long nextItemId) {
        Long actor=authorize(tripId,userId);
        if ((biasLatitude == null) != (biasLongitude == null))
            throw new IllegalArgumentException("Search location bias requires both coordinates.");
        var bias=biasLatitude==null?null:new Coordinates(biasLatitude,biasLongitude);
        var found = lookups.origins(tripId, userId, query, actor, bias, originItemId, nextItemId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(found);
    }
    /** One saved place looked up by its Google place ID (the traveller's remembered starting point); nothing is stored. */
    @GetMapping("/origin-place")
    public ResponseEntity<PlaceDestination> originPlace(
            @PathVariable Long tripId, @RequestParam Long userId, @RequestParam String placeId) {
        Long actor=authorize(tripId,userId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(lookups.originPlace(tripId,userId,placeId,actor));
    }
    @PostMapping
    public ResponseEntity<ExploreResponse> explore(@PathVariable Long tripId, @RequestBody ExploreRequest request,
            @RequestParam(defaultValue = "true") boolean usePreferences) {
        Long actor = authorize(tripId, request.userId());
        // "Show without preferences" sends usePreferences=false; hidden and already-planned places are still left out.
        var answer = explore.explore(tripId, request, actor, usePreferences);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(answer);
    }
    @PostMapping("/group")
    public ResponseEntity<GroupExploreService.Result> group(@PathVariable Long tripId,
            @Valid @RequestBody GroupExploreService.Request request) {
        var found = groupExplore.search(tripId, currentUser.require().getId(), request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(found);
    }
    @ExceptionHandler({IllegalArgumentException.class, DateTimeException.class})
    public ResponseEntity<ProblemDetail> invalid(RuntimeException exception) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
                ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage()));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<ProblemDetail> malformed() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
                ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid EXPLORE request values"));
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ProblemDetail> requestRejected(ResponseStatusException exception) {
        var body = exception instanceof CodedStatusException coded
                ? CodedStatusErrorHandler.withCode(coded)
                : ProblemDetail.forStatusAndDetail(exception.getStatusCode(), exception.getReason());
        return ResponseEntity.status(exception.getStatusCode()).cacheControl(CacheControl.noStore()).body(body);
    }
    @ExceptionHandler(ProviderUnavailableException.class)
    public ResponseEntity<ProblemDetail> unavailable(ProviderUnavailableException exception) {
        var problem=ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,exception.getMessage());
        problem.setProperty("code",exception.code());
        var response=ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore());
        if(exception.nextEligibleAt()!=null) {
            problem.setProperty("retryAt",exception.nextEligibleAt());
            long seconds = Duration.between(Instant.now(), exception.nextEligibleAt()).toSeconds();
            response.header("Retry-After", Long.toString(Math.max(1, seconds)));
        }
        return response.body(problem);
    }
}
