package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CoreTripOperations;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;

import com.ishita.tripcoordinatorplatform.request.CreateItineraryItemRequest;
import com.ishita.tripcoordinatorplatform.request.NoteRequest;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.response.ItineraryItemResponse;
import com.ishita.tripcoordinatorplatform.service.ItineraryItemParticipantService;
import com.ishita.tripcoordinatorplatform.service.ItineraryItemService;
import com.ishita.tripcoordinatorplatform.service.PlanNoteService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class ItineraryItemController {

    private final CoreTripOperations authorization;
    private final ItineraryItemService itineraryItemService;
    private final ItineraryItemParticipantService participantService;
    private final CurrentUser currentUser;
    private final PlanNoteService planNoteService;

    public ItineraryItemController(ItineraryItemService itineraryItemService,
                                   ItineraryItemParticipantService participantService,
                                   CoreTripOperations authorization,
                                   CurrentUser currentUser,
                                   PlanNoteService planNoteService) {
        this.planNoteService = planNoteService;
        this.currentUser = currentUser;
        this.authorization = authorization;
        this.itineraryItemService = itineraryItemService;
        this.participantService = participantService;
    }

    @PostMapping("/trips/{tripId}/itinerary/items")
    public ItineraryItemResponse createItineraryItem(
        @PathVariable Long tripId,
        @Valid @RequestBody CreateItineraryItemRequest request
    ) {
        return authorization.write(tripId, () -> {
            authorization.activity(tripId, request.getActivityId());
            authorization.reservation(tripId, request.getReservationId());
            if (request.getParticipantIds() != null) for (Long memberId : request.getParticipantIds()) authorization.member(tripId,
                    memberId);
            return participantService.describe(itineraryItemService.createItineraryItem(tripId,request));
        });
    }

    @GetMapping("/trips/{tripId}/itinerary/items")
    public List<ItineraryItemResponse> getItineraryItems(
        @PathVariable Long tripId
    ) {
        return authorization.read(tripId, () -> {
            return participantService.describeAll(tripId, itineraryItemService.getItineraryItems(tripId));
        });
    }

    @PutMapping("/trips/{tripId}/itinerary/items/{itemId}")
    public ItineraryItemResponse updateItineraryItem(
        @PathVariable Long tripId,
        @PathVariable Long itemId,
        @RequestParam(required = false) Long activityId,
        @RequestParam(required = false) Long reservationId,
        @Valid @RequestBody ItineraryItem updatedItem
    ) {
        Long userId = currentUser.require().getId();
        return authorization.write(tripId, () -> {
            authorization.reservation(tripId, reservationId);
            authorization.item(tripId, itemId);
            participantService.requireOnItemOrOwner(tripId, itemId, userId);
            authorization.activity(tripId, activityId);
            return participantService.describe(itineraryItemService.updateItineraryItem(
                tripId,
                itemId,
                activityId,
                reservationId,
                updatedItem
            ));
        });
    }

    @PutMapping("/trips/{tripId}/itinerary/items/{itemId}/note")
    public ItineraryItemResponse saveNote(
        @PathVariable Long tripId,
        @PathVariable Long itemId,
        @Valid @RequestBody NoteRequest request
    ) {
        Long userId = currentUser.require().getId();
        return authorization.write(tripId, () -> participantService.describe(planNoteService.save(userId, tripId, itemId, request.note())));
    }

    @DeleteMapping("/trips/{tripId}/itinerary/items/{itemId}")
    public void deleteItineraryItem(
        @PathVariable Long tripId,
        @PathVariable Long itemId
    ) {
        Long userId = currentUser.require().getId();
        authorization.write(tripId, () -> {
            authorization.item(tripId, itemId);
            participantService.requireOnItemOrOwner(tripId, itemId, userId);
            itineraryItemService.deleteItineraryItem(tripId, itemId);
            return null;
        });
    }
}
