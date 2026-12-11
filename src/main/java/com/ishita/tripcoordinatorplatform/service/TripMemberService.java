package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.notification.MemberNotices;
import com.ishita.tripcoordinatorplatform.repository.ItineraryConflictRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Service
public class TripMemberService {

    private final CurrentUser currentUser;
    private final TripAccessService access;
    private final ItineraryItemParticipantRepository participants;
    private final ItineraryConflictRepository conflicts;
    private final TripMemberRepository tripMemberRepository;
    private final TripRepository tripRepository;
    private final ItineraryItemRepository items;
    private final AIConversationService conversations;
    private final MemberNotices notices;
    private final TripProposalService proposalService;
    private final TripPollService pollService;

    public TripMemberService(
            TripMemberRepository tripMemberRepository,
            TripRepository tripRepository,
            CurrentUser currentUser,
            TripAccessService access,
            ItineraryItemParticipantRepository participants,
            ItineraryConflictRepository conflicts,
            ItineraryItemRepository items,
            AIConversationService conversations,
            MemberNotices notices,
            TripProposalService proposalService,
            TripPollService pollService
    ) {
        this.currentUser = currentUser;
        this.access = access;
        this.participants = participants;
        this.conflicts = conflicts;
        this.tripMemberRepository = tripMemberRepository;
        this.tripRepository = tripRepository;
        this.items = items;
        this.conversations = conversations;
        this.notices = notices;
        this.proposalService = proposalService;
        this.pollService = pollService;
    }

    // Every membership change locks the trip before reading the acting user's or target user's membership.
    // Do not load membership entities before this lock, even when the persistence context lasts for the whole request.
    private Trip requireOwnerForWrite(Long tripId) {
        Long actorId = currentUser.require().getId();
        Trip trip = tripRepository.lockForMembershipChange(tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found"));
        access.requireOwner(tripId, actorId);
        return trip;
    }

    @Transactional(readOnly = true)
    public List<TripMember> getMembers(Long tripId) {
        access.requireMember(tripId, currentUser.require().getId());

        return tripMemberRepository.findByTrip_Id(tripId);
    }

    @Transactional
    public void removeMember(Long tripId, Long userId) {
        requireOwnerForWrite(tripId);

        TripMember tripMember = tripMemberRepository
                .findByTrip_IdAndUser_Id(tripId, userId)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Trip member not found"
                        )
                );

        if (tripMember.getRole() == TripMemberRole.OWNER) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Trip owner cannot be removed"
            );
        }
        removeFromTrip(tripMember);
        notices.removed(tripMember);
    }

    @Transactional
    public void leave(Long tripId) {
        Long actorId = currentUser.require().getId();
        tripRepository.lockForMembershipChange(tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found"));
        TripMember tripMember = access.requireMember(tripId, actorId);
        if (tripMember.getRole() == TripMemberRole.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trip owner cannot leave the trip");
        }
        removeFromTrip(tripMember);
        TripMember owner = tripMemberRepository.findByTrip_IdAndRole(tripId, TripMemberRole.OWNER)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip owner not found"));
        notices.left(tripMember, owner);
    }

    private void removeFromTrip(TripMember tripMember) {
        conflicts.deleteAll(conflicts.findByTripMember_Id(tripMember.getId()));
        for (ItineraryItemParticipant participant : participants.findByTripMember_Id(tripMember.getId())) {
            ItineraryItem item = participant.getItineraryItem();
            boolean onlyOne = participants.countByItineraryItem_Id(item.getId()) == 1;
            participants.delete(participant);
            if (onlyOne) items.delete(item);
        }
        proposalService.removeMember(tripMember);
        List<TripPoll> tiedPolls = pollService.removeMember(tripMember);
        conversations.deleteForTripMember(tripMember.getTrip().getId(), tripMember.getUser().getId());
        tripMemberRepository.delete(tripMember);
        // Only now, so a plan added by the recount leaves them out.
        tiedPolls.forEach(pollService::recount);
    }

    @Transactional
    public TripMember updateMemberRole(
            Long tripId,
            Long userId,
            TripMemberRole newRole
    ) {
        requireOwnerForWrite(tripId);
        if (newRole == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Membership role is required");
        TripMember tripMember = tripMemberRepository
                .findByTrip_IdAndUser_Id(tripId, userId)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Trip member not found"
                        )
                );

        if (tripMember.getRole() == TripMemberRole.OWNER
                && newRole != TripMemberRole.OWNER) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Trip owner role cannot be changed"
            );
        }

        tripMember.setRole(newRole);

        return tripMemberRepository.save(tripMember);
    }
}
