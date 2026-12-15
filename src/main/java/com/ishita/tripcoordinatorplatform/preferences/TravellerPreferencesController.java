package com.ishita.tripcoordinatorplatform.preferences;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.request.SetupTextRequest;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * The preferences endpoints. They only ever work on the signed-in person's own preferences.
 * The trip ones also require the person to be a member of the trip (anyone else gets "Trip not found").
 */
@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class TravellerPreferencesController {
    private final CurrentUser current;
    private final TripAccessService access;
    private final TravellerPreferencesService preferences;
    private final PreferenceInterpreter interpreter;

    public TravellerPreferencesController(CurrentUser current, TripAccessService access, TravellerPreferencesService preferences,
                                          PreferenceInterpreter interpreter) {
        this.current = current;
        this.access = access;
        this.preferences = preferences;
        this.interpreter = interpreter;
    }

    @GetMapping("/me/preferences")
    public TravellerPreferences mine() {
        return preferences.mine(current.require().getId());
    }

    @PutMapping("/me/preferences")
    public TravellerPreferences saveMine(@RequestBody TravellerPreferences sent) {
        return preferences.saveMine(current.require().getId(), sent);
    }

    @PostMapping("/me/setup/interpret")
    public TravellerPreferences interpret(@Valid @RequestBody SetupTextRequest sent) {
        return interpreter.interpret(sent.text());
    }

    @GetMapping("/trips/{tripId}/me/preferences")
    public TravellerPreferences tripOverride(@PathVariable Long tripId) {
        return preferences.tripOverride(tripId, memberId(tripId));
    }

    @PutMapping("/trips/{tripId}/me/preferences")
    public TravellerPreferences saveTripOverride(@PathVariable Long tripId, @RequestBody TravellerPreferences sent) {
        return preferences.saveTripOverride(tripId, memberId(tripId), sent);
    }

    @DeleteMapping("/trips/{tripId}/me/preferences")
    public ResponseEntity<Void> deleteTripOverride(@PathVariable Long tripId) {
        preferences.deleteTripOverride(tripId, memberId(tripId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/trips/{tripId}/me/preferences/effective")
    public TravellerPreferences effective(@PathVariable Long tripId) {
        return preferences.effective(tripId, memberId(tripId));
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
