package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.ai.ConflictResolutionOption;
import com.ishita.tripcoordinatorplatform.ai.ConflictResolutionResponse;
import com.ishita.tripcoordinatorplatform.model.ItineraryConflict;
import com.ishita.tripcoordinatorplatform.model.ItineraryConflictStatus;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.repository.ItineraryConflictRepository;
import com.ishita.tripcoordinatorplatform.request.ApplyConflictResolutionRequest;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Service
public class ConflictResolutionService {

    private final ItineraryConflictRepository conflictRepository;
    private final ItineraryConflictService itineraryConflictService;
    private final ConflictSuggestions conflictSuggestions;
    private final ItineraryItemService itineraryItemService;

    public ConflictResolutionService(
            ItineraryConflictRepository conflictRepository,
            ItineraryConflictService itineraryConflictService,
            ConflictSuggestions conflictSuggestions,
            ItineraryItemService itineraryItemService
    ) {
        this.conflictRepository = conflictRepository;
        this.itineraryConflictService = itineraryConflictService;
        this.conflictSuggestions = conflictSuggestions;
        this.itineraryItemService = itineraryItemService;
    }

    // Suggestions are dropped one by one, so one unsafe move does not hide another valid one.
    public ConflictResolutionResponse suggestResolutions(
            Long tripId,
            Long tripMemberId,
            Long conflictId
    ) {
        ItineraryConflict conflict = validateConflictScope(tripId, tripMemberId, conflictId);

        if (conflict.getStatus() != ItineraryConflictStatus.OPEN) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This conflict is already resolved; refresh the itinerary."
            );
        }

        List<ConflictResolutionOption> valid = new ArrayList<>();
        for (ConflictResolutionOption option
                : conflictSuggestions.suggest(conflict.getFirstItem(), conflict.getSecondItem())) {
            try {
                validateOption(tripId, conflict, option);
                itineraryItemService.validateWithinTripDates(
                        conflict.getFirstItem().getItinerary().getTrip(),
                        option.getProposedStartDateTime(),
                        option.getProposedEndDateTime()
                );
                valid.add(option);
            } catch (IllegalArgumentException | ResponseStatusException invalid) {
                continue;
            }
        }

        ConflictResolutionResponse response = new ConflictResolutionResponse();
        response.setOptions(valid);
        if (valid.isEmpty()) {
            response.setExplanation(
                    "No verified schedule move is available. Fixed items cannot move; time-constrained items need "
                            + "verified rescheduling bounds, and flexible moves must stay within trip dates without "
                            + "another participant conflict."
            );
        }
        return response;
    }

    private void validateOption(Long tripId, ItineraryConflict conflict, ConflictResolutionOption option) {
        Long firstItemId = conflict.getFirstItem().getId();
        Long secondItemId = conflict.getSecondItem().getId();

        if (!Objects.equals(option.getItemId(), firstItemId) && !Objects.equals(option.getItemId(), secondItemId)) {
            throw new IllegalArgumentException("Suggested item does not belong to this conflict");
        }

        ItineraryItem item = getConflictItem(conflict, option.getItemId());

        if (!item.getFlexibility().canBeMovedFreely()) {
            throw new IllegalArgumentException("Only flexible itinerary items can be moved");
        }

        validateProposedTimes(option.getProposedStartDateTime(), option.getProposedEndDateTime());

        boolean stillOverlaps = itineraryConflictService.overlaps(
                item,
                option.getProposedStartDateTime(),
                option.getProposedEndDateTime(),
                getOtherConflictItem(conflict, option.getItemId())
        );

        if (stillOverlaps) {
            throw new IllegalArgumentException("Suggestion does not resolve the existing conflict");
        }

        boolean createsAnotherConflict = itineraryConflictService.wouldCreateParticipantConflict(
                tripId,
                option.getItemId(),
                option.getProposedStartDateTime(),
                option.getProposedEndDateTime()
        );

        if (createsAnotherConflict) {
            throw new IllegalArgumentException("Suggestion would create another participant conflict");
        }
    }

    @Transactional
    public ItineraryItem applyConflictResolution(
            Long tripId,
            Long tripMemberId,
            Long conflictId,
            ApplyConflictResolutionRequest request
    ) {

        ItineraryConflict conflict =
                validateConflictScope(
                        tripId,
                        tripMemberId,
                        conflictId
                );

        if (conflict.getStatus() != ItineraryConflictStatus.OPEN) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Itinerary conflict is no longer open"
            );
        }


        ItineraryItem itemToMove =
                getConflictItem(
                        conflict,
                        request.getItineraryItemId()
                );

        if (!itemToMove.getFlexibility().canBeMovedFreely()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Only flexible itinerary items can be moved"
            );
        }

        try {
            validateProposedTimes(
                    request.getProposedStartDateTime(),
                    request.getProposedEndDateTime()
            );
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    exception.getMessage(),
                    exception
            );
        }

        itineraryItemService.validateWithinTripDates(
                itemToMove.getItinerary().getTrip(),
                request.getProposedStartDateTime(),
                request.getProposedEndDateTime()
        );

        ItineraryItem otherConflictItem =
                getOtherConflictItem(
                        conflict,
                        itemToMove.getId()
                );

        boolean stillOverlaps =
                itineraryConflictService.overlaps(
                        itemToMove,
                        request.getProposedStartDateTime(),
                        request.getProposedEndDateTime(),
                        otherConflictItem
                );

        if (stillOverlaps) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Proposed time does not resolve the existing conflict"
            );
        }

        boolean createsAnotherConflict =
                itineraryConflictService.wouldCreateParticipantConflict(
                        tripId,
                        itemToMove.getId(),
                        request.getProposedStartDateTime(),
                        request.getProposedEndDateTime()
                );

        if (createsAnotherConflict) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Proposed time would create another participant conflict"
            );
        }

        return itineraryItemService.updateItineraryItemTimes(
                tripId,
                itemToMove,
                request.getProposedStartDateTime(),
                request.getProposedEndDateTime()
        );
    }

    private ItineraryConflict validateConflictScope(
            Long tripId,
            Long tripMemberId,
            Long conflictId
    ) {
        ItineraryConflict conflict = conflictRepository.findById(conflictId)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Itinerary conflict not found"
                        )
                );

        Long conflictTripId =
                conflict.getFirstItem()
                        .getItinerary()
                        .getTrip()
                        .getId();

        Long conflictTripMemberId =
                conflict.getTripMember().getId();

        if (!conflictTripId.equals(tripId)
                || !conflictTripMemberId.equals(tripMemberId)) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Itinerary conflict not found"
            );
        }

        return conflict;
    }


    private ItineraryItem getConflictItem(
            ItineraryConflict conflict,
            Long itineraryItemId
    ) {

        if (Objects.equals(conflict.getFirstItem().getId(), itineraryItemId)) {
            return conflict.getFirstItem();
        }

        if (Objects.equals(conflict.getSecondItem().getId(), itineraryItemId)) {
            return conflict.getSecondItem();
        }

        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Itinerary item does not belong to this conflict"
        );
    }

    private void validateProposedTimes(
            LocalDateTime proposedStartDateTime,
            LocalDateTime proposedEndDateTime
    ) {

        if (proposedStartDateTime == null) {
            throw new IllegalArgumentException(
                    "Proposed start time is required"
            );
        }

        if (proposedEndDateTime != null && !proposedEndDateTime.isAfter(proposedStartDateTime)) {
            throw new IllegalArgumentException(
                    "Proposed end time must be after start time"
            );
        }
    }

    private ItineraryItem getOtherConflictItem(
            ItineraryConflict conflict,
            Long itineraryItemId
    ) {

        if (Objects.equals(
                conflict.getFirstItem().getId(),
                itineraryItemId
        )) {
            return conflict.getSecondItem();
        }

        return conflict.getFirstItem();
    }

}
