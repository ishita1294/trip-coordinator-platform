package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.intelligence.explore.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.converter.HttpMessageNotReadableException;

@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type = org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
@RestController
@RequestMapping("/trips/{tripId}/explore")
public class ExploreController {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ExploreController.class);
    private final com.ishita.tripcoordinatorplatform.auth.CurrentUser currentUser;
    private final com.ishita.tripcoordinatorplatform.auth.TripAccessService access;
    private Long authorize(Long tripId, Long travelerId) {
        long started = System.nanoTime();
        Long actorId = currentUser.require().getId();
        long actorResolved = System.nanoTime();
        try {
            access.requireMembership(tripId, actorId);
            if (travelerId == null || travelerId <= 0) throw new IllegalArgumentException("Select a trip traveler");
            if (!actorId.equals(travelerId)) access.requireMembership(tripId, travelerId);
            return actorId;
        } finally {
            // No actor IDs, JWTs or trip/location content. Includes denied membership checks.
            log.info("EXPLORE authorization: actorResolutionMillis={}, membershipMillis={}",
                    (actorResolved-started)/1_000_000, (System.nanoTime()-actorResolved)/1_000_000);
        }
    }
    private final ExploreService explore;
    private final com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities opportunities;
    private final ExploreScenarios scenarios;
    public ExploreController(ExploreService explore, com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities opportunities, ExploreScenarios scenarios, com.ishita.tripcoordinatorplatform.auth.CurrentUser currentUser, com.ishita.tripcoordinatorplatform.auth.TripAccessService access) { this.currentUser = currentUser; this.access = access; this.explore = explore; this.opportunities = opportunities; this.scenarios = scenarios; }
    @org.springframework.beans.factory.annotation.Autowired private ExploreRestPlanning restPlanning;
    @org.springframework.beans.factory.annotation.Autowired private ExplorePlanService plans;
    // Preview performs checks only. The separate Add endpoint requires explicit approval and rechecks them.
    @PostMapping("/plan/preview")
    public ResponseEntity<ExplorePlanService.Preview> planPreview(@PathVariable Long tripId,@RequestBody ExplorePlanService.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(plans.preview(tripId,
                authorize(tripId,request.context()==null?null:request.context().userId()),request));
    }
    @PostMapping("/plan/apply")
    public ResponseEntity<ExplorePlanService.Added> applyPlan(@PathVariable Long tripId,@RequestBody ExplorePlanService.Apply request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(plans.apply(tripId,
                authorize(tripId,request.plan()==null||request.plan().context()==null?null:request.plan().context().userId()),request));
    }
    @PostMapping("/rest-plan")
    public ResponseEntity<ExploreRestPlanning.Result> restPlan(@PathVariable Long tripId,@RequestBody ExploreRestPlanning.Request request){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(restPlanning.assess(tripId,request,authorize(tripId,request.context()==null?null:request.context().userId())));}
    public record OpportunityRequest(Long userId, java.util.Map<Long,String> timeZoneClarifications, java.util.Map<Long,java.time.Instant> completedAt, java.util.Map<Long,java.time.Instant> expectedEnds) {}
    @PostMapping("/bootstrap")
    public ResponseEntity<ExploreService.Bootstrap> bootstrap(@PathVariable Long tripId, @RequestBody OpportunityRequest request) {
        authorize(tripId, request.userId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(request.expectedEnds()==null || request.expectedEnds().isEmpty() ? explore.bootstrap(tripId,request.userId(),request.timeZoneClarifications()==null ? java.util.Map.of() : request.timeZoneClarifications(),request.completedAt()==null ? java.util.Map.of() : request.completedAt()) : explore.bootstrap(tripId,request.userId(),request.timeZoneClarifications()==null ? java.util.Map.of() : request.timeZoneClarifications(),request.completedAt()==null ? java.util.Map.of() : request.completedAt(),request.expectedEnds()));
    }
    @GetMapping("/opportunities")
    public ResponseEntity<com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Schedule> opportunities(@PathVariable Long tripId, @RequestParam Long userId) {
        authorize(tripId, userId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(opportunities.read(tripId, userId, java.util.Map.of(), java.time.Instant.now()));
    }
    @PostMapping("/opportunities")
    public ResponseEntity<com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Schedule> clarify(@PathVariable Long tripId, @RequestBody OpportunityRequest request) {
        authorize(tripId, request.userId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(request.expectedEnds()==null || request.expectedEnds().isEmpty() ? opportunities.read(tripId,request.userId(),request.timeZoneClarifications()==null?java.util.Map.of():request.timeZoneClarifications(),request.completedAt()==null?java.util.Map.of():request.completedAt(),java.time.Instant.now()) : opportunities.read(tripId,request.userId(),request.timeZoneClarifications()==null?java.util.Map.of():request.timeZoneClarifications(),request.completedAt()==null?java.util.Map.of():request.completedAt(),request.expectedEnds(),java.time.Instant.now()));
    }
    @PostMapping("/scenarios")
    public ResponseEntity<ExploreScenarios.Response> scenarios(@PathVariable Long tripId, @RequestBody ExploreScenarios.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scenarios.compare(tripId, request, authorize(tripId, request.context() == null ? null : request.context().userId())));
    }

    public record ContextConfirmation(Long userId, com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext.Selection selection, java.util.Map<Long,String> timeZoneClarifications) {}
    @PostMapping("/context")
    public ResponseEntity<com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver.Resolution> confirmContext(@PathVariable Long tripId, @RequestBody ContextConfirmation request) {
        Long actor = authorize(tripId, request.userId());
        if (request.selection() == null) throw new IllegalArgumentException("Select the commitment to confirm.");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(explore.context(tripId, request.userId(), request.selection().itineraryItemId(), actor, request.selection(), request.timeZoneClarifications() == null ? java.util.Map.of() : request.timeZoneClarifications()));
    }
    @GetMapping("/context")
    public ResponseEntity<com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver.Resolution> context(@PathVariable Long tripId, @RequestParam Long userId, @RequestParam(required = false) Long itineraryItemId, @RequestParam(required = false) String meetingPointQuery) {
        Long actor = authorize(tripId,userId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(meetingPointQuery == null ? explore.context(tripId,userId,itineraryItemId,actor) : explore.meetingPoints(tripId,userId,itineraryItemId,meetingPointQuery,actor));
    }
    @PostMapping("/window-preview")
    public ResponseEntity<ExploreService.WindowPreview> windowPreview(@PathVariable Long tripId, @RequestBody ExploreRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(explore.windowPreview(tripId,request,authorize(tripId,request.userId())));
    }
    @GetMapping("/origins")
    public ResponseEntity<java.util.List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination>> origins(@PathVariable Long tripId, @RequestParam Long userId, @RequestParam String query,
            @RequestParam(required=false) Double biasLatitude, @RequestParam(required=false) Double biasLongitude,
            @RequestParam(required=false) Long originItemId, @RequestParam(required=false) Long nextItemId) {
        Long actor=authorize(tripId,userId);
        if((biasLatitude==null)!=(biasLongitude==null)) throw new IllegalArgumentException("Search location bias requires both coordinates.");
        var bias=biasLatitude==null?null:new com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates(biasLatitude,biasLongitude);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(explore.origins(tripId,userId,query,actor,bias,originItemId,nextItemId));
    }
    @PostMapping
    public ResponseEntity<ExploreResponse> explore(@PathVariable Long tripId, @RequestBody ExploreRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(explore.explore(tripId, request, authorize(tripId, request.userId())));
    }
    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class})
    public ResponseEntity<ProblemDetail> invalid(RuntimeException exception) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
                ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage()));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> malformed() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
                ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid EXPLORE request values"));
    }
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<ProblemDetail> requestRejected(org.springframework.web.server.ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).cacheControl(CacheControl.noStore()).body(
                ProblemDetail.forStatusAndDetail(exception.getStatusCode(), exception.getReason()));
    }
    @ExceptionHandler(ProviderUnavailableException.class)
    public ResponseEntity<ProblemDetail> unavailable(ProviderUnavailableException exception) {
        var problem=ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,exception.getMessage());
        problem.setProperty("code",exception.code());
        var response=ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore());
        if(exception.nextEligibleAt()!=null) {
            problem.setProperty("retryAt",exception.nextEligibleAt());
            response.header("Retry-After",Long.toString(Math.max(1,java.time.Duration.between(java.time.Instant.now(),exception.nextEligibleAt()).toSeconds())));
        }
        return response.body(problem);
    }
}
