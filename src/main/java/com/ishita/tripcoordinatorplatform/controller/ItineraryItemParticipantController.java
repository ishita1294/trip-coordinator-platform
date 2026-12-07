package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CoreTripOperations;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;


import com.ishita.tripcoordinatorplatform.model.ItineraryItemParticipant;
import com.ishita.tripcoordinatorplatform.model.User;
import com.ishita.tripcoordinatorplatform.notification.ParticipantNotices;
import com.ishita.tripcoordinatorplatform.response.ItineraryItemResponse;
import com.ishita.tripcoordinatorplatform.service.ItineraryItemParticipantService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class ItineraryItemParticipantController {

    private final CoreTripOperations authorization;
    private final ItineraryItemParticipantService participantService;
    private final CurrentUser currentUser;
    private final ParticipantNotices notices;

    public ItineraryItemParticipantController(
        ItineraryItemParticipantService participantService,
        CoreTripOperations authorization,
        CurrentUser currentUser,
        ParticipantNotices notices
    ) {
        this.notices = notices;
        this.currentUser = currentUser;
        this.authorization = authorization;
        this.participantService = participantService;
    }

    @PostMapping(
        "/trips/{tripId}/itinerary/items/{itemId}/participants/{tripMemberId}"
    )
    public ItineraryItemParticipant addParticipant(
        @PathVariable Long tripId,
        @PathVariable Long itemId,
        @PathVariable Long tripMemberId
    ) {
        User actor = currentUser.require();
        return authorization.write(tripId, () -> {
            authorization.item(tripId, itemId);
            authorization.member(tripId, tripMemberId);
            participantService.requireOnItemOrOwner(tripId, itemId, actor.getId());
            ItineraryItemParticipant participant = participantService.addParticipant(tripId, itemId, tripMemberId);
            notices.added(actor, participant);
            return participant;
        });
    }

    @DeleteMapping("/trips/{tripId}/itinerary/items/{itemId}/participants/me")
    public ItineraryItemResponse leave(@PathVariable Long tripId, @PathVariable Long itemId) {
        Long userId = currentUser.require().getId();
        return authorization.write(tripId, () -> {
            authorization.item(tripId, itemId);
            return participantService.leave(tripId, itemId, userId);
        });
    }

    @GetMapping("/trips/{tripId}/itinerary/items/{itemId}/participants")
    public List<ItineraryItemParticipant> getParticipants(
        @PathVariable Long tripId,
        @PathVariable Long itemId
    ) {
        return authorization.read(tripId, () -> {
            authorization.item(tripId, itemId);
            return participantService.getParticipants(tripId, itemId);
        });
    }

}
