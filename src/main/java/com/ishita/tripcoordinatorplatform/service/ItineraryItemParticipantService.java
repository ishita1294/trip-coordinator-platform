package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.ItineraryConflictStatus;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemParticipant;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.repository.ItineraryConflictRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.response.ItineraryItemResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class ItineraryItemParticipantService {

    private final ItineraryItemParticipantRepository participantRepository;
    private final ItineraryItemRepository itineraryItemRepository;
    private final TripMemberRepository tripMemberRepository;
    private final ItineraryConflictService itineraryConflictService;
    private final ItineraryConflictRepository conflictRepository;

    public ItineraryItemParticipantService(
            ItineraryItemParticipantRepository participantRepository,
            ItineraryItemRepository itineraryItemRepository,
            TripMemberRepository tripMemberRepository,
            ItineraryConflictService itineraryConflictService,
            ItineraryConflictRepository conflictRepository
    ) {
        this.participantRepository = participantRepository;
        this.itineraryItemRepository = itineraryItemRepository;
        this.tripMemberRepository = tripMemberRepository;
        this.itineraryConflictService = itineraryConflictService;
        this.conflictRepository = conflictRepository;
    }

    @Transactional
    public ItineraryItemParticipant addParticipant(
            Long tripId,
            Long itineraryItemId,
            Long tripMemberId
    ) {
        ItineraryItem itineraryItem = itineraryItemRepository.findByIdAndItinerary_Trip_Id(itineraryItemId,tripId)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Itinerary item not found for this trip"
                        )
                );

        TripMember tripMember = tripMemberRepository.findById(tripMemberId)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Trip member not found"
                        )
                );

        Long itemTripId =
                itineraryItem.getItinerary().getTrip().getId();

        Long memberTripId =
                tripMember.getTrip().getId();

        if (!itemTripId.equals(memberTripId)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Trip member does not belong to this itinerary item's trip"
            );
        }

        if (participantRepository
                .existsByItineraryItem_IdAndTripMember_Id(
                        itineraryItemId,
                        tripMemberId
                )) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Trip member is already a participant in this itinerary item"
            );
        }

        List<ItineraryItem> conflictingItems =
                itineraryConflictService.findParticipantConflicts(
                        tripId,
                        itineraryItemId,
                        tripMemberId
                );

        ItineraryItemParticipant participant =
                new ItineraryItemParticipant();

        participant.setItineraryItem(itineraryItem);
        participant.setTripMember(tripMember);

        ItineraryItemParticipant savedParticipant =
                participantRepository.save(participant);

        if (!conflictingItems.isEmpty()) {
            itineraryConflictService.createMemberOverlapConflicts(
                    itineraryItem,
                    tripMember,
                    conflictingItems
            );
        }

        return savedParticipant;
    }

    public List<ItineraryItemParticipant> getParticipants(
            Long tripId,
            Long itineraryItemId
    ) {

        itineraryItemRepository
                .findByIdAndItinerary_Trip_Id(itineraryItemId, tripId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Itinerary item not found for this trip"
                ));

        return participantRepository.findByItineraryItem_Id(itineraryItemId);
    }

    public boolean isOnItemOrOwner(Long tripId, Long itineraryItemId, Long userId) {
        return tripMemberRepository.findByTrip_IdAndUser_Id(tripId, userId)
                .map(member -> member.getRole() == TripMemberRole.OWNER
                        || participantRepository.existsByItineraryItem_IdAndTripMember_Id(itineraryItemId, member.getId()))
                .orElse(false);
    }

    public void requireOnItemOrOwner(Long tripId, Long itineraryItemId, Long userId) {
        memberOf(tripId, userId);
        if (!isOnItemOrOwner(tripId, itineraryItemId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only people on this item or the trip owner can do this");
        }
    }

    @Transactional
    public ItineraryItemResponse leave(Long tripId, Long itineraryItemId, Long userId) {
        TripMember member = memberOf(tripId, userId);
        ItineraryItemParticipant mine = participantRepository
                .findByItineraryItem_IdAndTripMember_Id(itineraryItemId, member.getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "You are not a participant in this itinerary item"
                ));

        if (participantRepository.countByItineraryItem_Id(itineraryItemId) == 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "An itinerary item needs at least one participant"
            );
        }

        participantRepository.delete(mine);

        // Overlaps for an item the member is no longer going to are no longer a problem.
        conflictRepository.findByFirstItem_IdOrSecondItem_Id(itineraryItemId, itineraryItemId).stream()
                .filter(conflict -> conflict.getTripMember().getId().equals(member.getId())
                        && conflict.getStatus() == ItineraryConflictStatus.OPEN)
                .forEach(conflict -> conflict.setStatus(ItineraryConflictStatus.RESOLVED));

        return describe(mine.getItineraryItem());
    }

    public ItineraryItemResponse describe(ItineraryItem item) {
        return new ItineraryItemResponse(item, going(participantRepository.findByItineraryItem_Id(item.getId())));
    }

    @Transactional(readOnly = true)
    public List<ItineraryItemResponse> describeAll(Long tripId, List<ItineraryItem> items) {
        Map<Long, List<ItineraryItemParticipant>> byItem = participantRepository
                .findByItineraryItem_Itinerary_Trip_Id(tripId).stream()
                .collect(Collectors.groupingBy(participant -> participant.getItineraryItem().getId()));
        return items.stream()
                .map(item -> new ItineraryItemResponse(item, going(byItem.getOrDefault(item.getId(), List.of()))))
                .toList();
    }

    private List<ItineraryItemResponse.Going> going(List<ItineraryItemParticipant> participants) {
        return participants.stream()
                .map(participant -> new ItineraryItemResponse.Going(
                        participant.getTripMember().getId(),
                        participant.getTripMember().getUser().getDisplayName()))
                .toList();
    }

    private TripMember memberOf(Long tripId, Long userId) {
        return tripMemberRepository.findByTrip_IdAndUser_Id(tripId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip member not found"));
    }
}
