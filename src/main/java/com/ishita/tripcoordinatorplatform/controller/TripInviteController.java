package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.response.TripInviteResponse;
import com.ishita.tripcoordinatorplatform.service.TripInviteService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class TripInviteController {

    public record InviteRequest(
            @NotBlank @Size(max = 255) @Pattern(regexp = "\\s*[^\\s@]+@[^\\s@]+\\.[^\\s@]+\\s*",
                    message = "A valid email address is required") String email
    ) {
    }

    private final TripInviteService tripInviteService;
    private final CurrentUser currentUser;

    public TripInviteController(TripInviteService tripInviteService, CurrentUser currentUser) {
        this.tripInviteService = tripInviteService;
        this.currentUser = currentUser;
    }

    @PostMapping("/trips/{tripId}/invites")
    public TripInviteResponse invite(@PathVariable Long tripId, @Valid @RequestBody InviteRequest request) {
        return tripInviteService.invite(currentUser.require(), tripId, request.email());
    }

    @GetMapping("/trips/{tripId}/invites")
    public List<TripInviteResponse> getTripInvites(@PathVariable Long tripId) {
        return tripInviteService.getTripInvites(currentUser.require(), tripId);
    }

    @DeleteMapping("/trips/{tripId}/invites/{inviteId}")
    public void cancel(@PathVariable Long tripId, @PathVariable Long inviteId) {
        tripInviteService.cancel(currentUser.require(), tripId, inviteId);
    }

    @GetMapping("/me/invites")
    public List<TripInviteResponse> getMyInvites() {
        return tripInviteService.getMyInvites(currentUser.require());
    }

    @PostMapping("/me/invites/{inviteId}/accept")
    public TripInviteResponse accept(@PathVariable Long inviteId) {
        return tripInviteService.accept(currentUser.require(), inviteId);
    }

    @PostMapping("/me/invites/{inviteId}/decline")
    public TripInviteResponse decline(@PathVariable Long inviteId) {
        return tripInviteService.decline(currentUser.require(), inviteId);
    }
}
