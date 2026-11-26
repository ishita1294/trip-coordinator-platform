package com.ishita.tripcoordinatorplatform.feedback;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import java.util.ArrayList;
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
    public record HiddenPlaces(List<String> placeIds) {}

    /** One hidden place; the name is looked up fresh each time and is null when Google cannot give it right now. */
    public record HiddenPlace(String placeId, String name) {}

    public record HiddenPlaceNames(List<HiddenPlace> places) {}

    /** The most hidden places we look names up for in one request, so the list can never cost many Google calls. */
    private static final int MAX_NAMES = 20;

    private final CurrentUser current;
    private final TripAccessService access;
    private final RecommendationFeedbackService feedback;
    private final PlacesProvider placeNames;

    public RecommendationFeedbackController(CurrentUser current, TripAccessService access, RecommendationFeedbackService feedback,
            PlacesProvider placeNames) {
        this.current = current;
        this.access = access;
        this.feedback = feedback;
        this.placeNames = placeNames;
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

    @GetMapping("/hidden/names")
    public HiddenPlaceNames hiddenNames(@PathVariable Long tripId) {
        var ids = feedback.placesToHide(tripId, memberId(tripId));
        var places = new ArrayList<HiddenPlace>();
        for (String id : ids.stream().limit(MAX_NAMES).toList()) places.add(new HiddenPlace(id, nameOf(id)));
        return new HiddenPlaceNames(places);
    }

    private String nameOf(String placeId) {
        try {
            return placeNames.placeName(placeId);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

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
