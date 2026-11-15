package com.ishita.tripcoordinatorplatform.feedback;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * The recommendation feedback endpoints. They only work for a member of the trip (anyone else gets "Trip not found")
 * and only ever use the signed-in person's own feedback.
 */
@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/trips/{tripId}/recommendation-feedback")
public class RecommendationFeedbackController {
    /** The places to leave out of recommendations. */
    public record HiddenPlaces(List<String> placeIds) {}

    private final CurrentUser current;
    private final TripAccessService access;
    private final RecommendationFeedbackService feedback;

    public RecommendationFeedbackController(CurrentUser current, TripAccessService access, RecommendationFeedbackService feedback) {
        this.current = current;
        this.access = access;
        this.feedback = feedback;
    }

    @PostMapping
    public RecommendationFeedbackView save(@PathVariable Long tripId, @RequestBody RecommendationFeedbackRequest sent) {
        return feedback.save(tripId, memberId(tripId), sent);
    }

    @DeleteMapping("/dismissals/{placeId}")
    public ResponseEntity<Void> undoDismissal(@PathVariable Long tripId, @PathVariable String placeId) {
        feedback.undoDismissal(tripId, memberId(tripId), placeId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/hidden")
    public HiddenPlaces hidden(@PathVariable Long tripId) {
        return new HiddenPlaces(feedback.placesToHide(tripId, memberId(tripId)));
    }

    /** The signed-in person's id, after checking they belong to the trip. */
    private Long memberId(Long tripId) {
        Long userId = current.require().getId();
        access.requireMembership(tripId, userId);
        return userId;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> refused(IllegalArgumentException problem) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, problem.getMessage()));
    }
}
