package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.ItineraryConflictRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.response.ItineraryConflictResponse;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
public class ItineraryConflictService {

    private final ItineraryItemParticipantRepository participantRepository;
    private final ItineraryItemRepository itineraryItemRepository;
    private final ItineraryConflictRepository conflictRepository;

    public ItineraryConflictService(ItineraryItemParticipantRepository participantRepository,
                                    ItineraryItemRepository itineraryItemRepository,
                                    ItineraryConflictRepository conflictRepository) {
        this.participantRepository = participantRepository;
        this.itineraryItemRepository = itineraryItemRepository;
        this.conflictRepository = conflictRepository;
    }

    public List<ItineraryItem> findParticipantConflicts(
            Long tripId,
            Long itineraryItemId,
            Long tripMemberId
    ) {
        ItineraryItem currentItem = itineraryItemRepository
                .findByIdAndItinerary_Trip_Id(itineraryItemId, tripId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Itinerary item not found for this trip"
                ));

        List<ItineraryItemParticipant> memberParticipations =
                participantRepository.findByTripMember_Id(tripMemberId);

        List<ItineraryItem> conflictingItems = new ArrayList<>();

        for (ItineraryItemParticipant participation : memberParticipations) {

            ItineraryItem otherItem = participation.getItineraryItem();

            if (otherItem.getId().equals(itineraryItemId)) {
                continue;
            }

            boolean overlaps = overlaps(
                    currentItem,
                    currentItem.getStartDateTime(),
                    currentItem.getEndDateTime(),
                    otherItem
            );

            if (overlaps) {
                conflictingItems.add(otherItem);
            }
        }

        return conflictingItems;
    }

    public void createMemberOverlapConflicts(
            ItineraryItem currentItem,
            TripMember tripMember,
            List<ItineraryItem> conflictingItems
    ) {
        for (ItineraryItem conflictingItem : conflictingItems) {

            ItineraryConflict conflict = new ItineraryConflict();

            conflict.setType(ItineraryConflictType.MEMBER_OVERLAP);
            conflict.setStatus(ItineraryConflictStatus.OPEN);
            conflict.setFirstItem(currentItem);
            conflict.setSecondItem(conflictingItem);
            conflict.setTripMember(tripMember);

            conflictRepository.save(conflict);
        }
    }

    public List<ItineraryConflictResponse> getConflictsForMember(
            Long tripId,
            Long tripMemberId
    ) {
        List<ItineraryConflict> conflicts = conflictRepository
                .findByFirstItem_Itinerary_Trip_IdAndTripMember_Id(
                        tripId,
                        tripMemberId
                );
        List<ItineraryConflictResponse> responses = new ArrayList<>();

        for (ItineraryConflict conflict : conflicts) {
            responses.add(toResponse(conflict));
        }

        return responses;

    }

    @Transactional
    public void deleteConflictsForItem(Long itemId) {
        conflictRepository.deleteAll(conflictRepository.findByFirstItem_IdOrSecondItem_Id(itemId, itemId));
    }

    @Transactional
    public void reconcileConflictsForItem(Long tripId, Long itemId) {

        ItineraryItem currentItem = itineraryItemRepository
                .findByIdAndItinerary_Trip_Id(itemId, tripId)
                .orElseThrow(() -> new IllegalArgumentException("Itinerary item not found"));

        List<ItineraryConflict> conflicts =
                conflictRepository.findByFirstItem_IdOrSecondItem_Id(itemId, itemId);

        for (ItineraryConflict conflict : conflicts) {

            if (conflict.getStatus() != ItineraryConflictStatus.OPEN) {
                continue;
            }

            ItineraryItem otherItem = conflict.getFirstItem().getId().equals(itemId)
                            ? conflict.getSecondItem()
                            : conflict.getFirstItem();

            boolean stillOverlaps = overlaps(
                    currentItem,
                    currentItem.getStartDateTime(),
                    currentItem.getEndDateTime(),
                    otherItem
            );

            if (!stillOverlaps) {
                conflict.setStatus(ItineraryConflictStatus.RESOLVED);
                conflictRepository.save(conflict);
            }
        }

        List<ItineraryItemParticipant> participants = participantRepository.findByItineraryItem_Id(itemId);
        for (ItineraryItemParticipant participant : participants) {

            Long tripMemberId = participant.getTripMember().getId();

            List<ItineraryItem> conflictingItems =
                    findParticipantConflicts(
                            tripId,
                            itemId,
                            tripMemberId
                    );


            for (ItineraryItem conflictingItem : conflictingItems) {

// The item order may be reversed in the stored conflict.
                Optional<ItineraryConflict> existingConflict = conflicts.stream()
                        .filter(conflict ->
                                conflict.getTripMember().getId().equals(tripMemberId)
                                        &&
                                        (
                                                (conflict.getFirstItem().getId().equals(itemId)
                                                        && conflict.getSecondItem().getId().equals(conflictingItem.getId()))
                                                        ||
                                                        (conflict.getSecondItem().getId().equals(itemId)
                                                                && conflict.getFirstItem().getId().equals(conflictingItem.getId()))
                                        )
                        )
                        .findFirst();

                // If this item pair conflicted before and was resolved, reopen that
// existing conflict instead of creating a duplicate database row.
                if (existingConflict.isPresent()) {
                    ItineraryConflict conflict = existingConflict.get();

                    if (conflict.getStatus() == ItineraryConflictStatus.RESOLVED) {
                        conflict.setStatus(ItineraryConflictStatus.OPEN);
                        conflictRepository.save(conflict);
                    }
                } else {
                    createMemberOverlapConflicts(
                            currentItem,
                            participant.getTripMember(),
                            List.of(conflictingItem)
                    );
                }
            }
        }
    }

    private ItineraryConflictResponse toResponse(
            ItineraryConflict conflict
    ) {
        ItineraryConflictResponse response =
                new ItineraryConflictResponse();

        response.setId(conflict.getId());
        response.setType(conflict.getType());
        response.setStatus(conflict.getStatus());
        response.setTripMemberId(conflict.getTripMember().getId());

        response.setMemberName(conflict.getTripMember().getUser().getName());
        response.setFirstItemId(conflict.getFirstItem().getId());

        response.setFirstItemTitle(conflict.getFirstItem().getTitle());
        response.setSecondItemId(conflict.getSecondItem().getId());
        response.setSecondItemTitle(conflict.getSecondItem().getTitle());
        return response;
    }

    public boolean wouldCreateParticipantConflict(
            Long tripId,
            Long itineraryItemId,
            LocalDateTime proposedStartDateTime,
            LocalDateTime proposedEndDateTime
    ) {

        // Also verifies that the item belongs to this trip.
        ItineraryItem movedItem = itineraryItemRepository
                .findByIdAndItinerary_Trip_Id(itineraryItemId, tripId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Itinerary item not found"
                ));

        List<ItineraryItemParticipant> participants =
                participantRepository.findByItineraryItem_Id(itineraryItemId);

        for (ItineraryItemParticipant participant : participants) {

            Long tripMemberId = participant.getTripMember().getId();

            List<ItineraryItemParticipant> memberParticipations =
                    participantRepository.findByTripMember_Id(tripMemberId);

            for (ItineraryItemParticipant memberParticipation : memberParticipations) {

                ItineraryItem otherItem =
                        memberParticipation.getItineraryItem();

                if (otherItem.getId().equals(itineraryItemId)) {
                    continue;
                }

                boolean overlaps = overlaps(
                        movedItem,
                        proposedStartDateTime,
                        proposedEndDateTime,
                        otherItem
                );

                if (overlaps) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Determines definite overlap without assuming a duration for unknown ends.
     * Touching boundaries, such as 10:00–11:00 and 11:00–12:00,
     * are not considered an overlap.
     */
    boolean overlaps(
            Instant firstStart,
            Instant firstEnd,
            Instant secondStart,
            Instant secondEnd
    ) {
        if (firstEnd != null && secondEnd != null) {
            return firstStart.isBefore(secondEnd) && firstEnd.isAfter(secondStart);
        }
        if (firstStart.equals(secondStart)) {
            return true;
        }
        if (firstStart.isBefore(secondStart)) {
            return firstEnd != null && firstEnd.isAfter(secondStart);
        }
        return secondEnd != null && secondEnd.isAfter(firstStart);
    }

    // Each item's local times are read in its own zone; if either zone is unknown, both are read in the same zone.
    boolean overlaps(
            ItineraryItem first,
            LocalDateTime firstStart,
            LocalDateTime firstEnd,
            ItineraryItem second
    ) {
        ZoneId firstZone = zoneOf(first);
        ZoneId secondZone = zoneOf(second);

        if (firstZone == null || secondZone == null) {
            firstZone = ZoneOffset.UTC;
            secondZone = ZoneOffset.UTC;
        }

        return overlaps(
                instant(firstStart, firstZone),
                instant(firstEnd, firstZone),
                instant(second.getStartDateTime(), secondZone),
                instant(second.getEndDateTime(), secondZone)
        );
    }

    private ZoneId zoneOf(ItineraryItem item) {
        String timeZone = item.getTimeZone();
        if (timeZone == null || timeZone.isBlank()) {
            return null;
        }
        return ZoneId.of(timeZone);
    }

    private Instant instant(LocalDateTime local, ZoneId zone) {
        if (local == null) {
            return null;
        }
        return local.atZone(zone).toInstant();
    }
}
