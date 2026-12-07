package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemParticipant;
import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripInvite;
import com.ishita.tripcoordinatorplatform.model.TripInviteStatus;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.model.User;
import com.ishita.tripcoordinatorplatform.notification.InviteNotices;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.repository.TripInviteRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.response.TripInviteResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Service
public class TripInviteService {

    static final int MAX_PENDING_INVITES = 20;

    private final TripAccessService access;
    private final TripRepository trips;
    private final TripMemberRepository members;
    private final TripInviteRepository invites;
    private final ItineraryItemRepository items;
    private final ItineraryItemParticipantRepository participants;
    private final InviteNotices notices;

    public TripInviteService(TripAccessService access, TripRepository trips, TripMemberRepository members,
                             TripInviteRepository invites, ItineraryItemRepository items,
                             ItineraryItemParticipantRepository participants, InviteNotices notices) {
        this.access = access;
        this.trips = trips;
        this.members = members;
        this.invites = invites;
        this.items = items;
        this.participants = participants;
        this.notices = notices;
    }

    // Same rule as membership changes: lock the trip before reading anything else about it.
    private Trip lockTrip(Long tripId) {
        return trips.lockForMembershipChange(tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found"));
    }

    @Transactional
    public TripInviteResponse invite(User actor, Long tripId, String rawEmail) {
        Trip trip = lockTrip(tripId);
        access.requireOwner(tripId, actor.getId());

        // Stored trimmed and lower-case, so it can be compared directly with other invites.
        String email = rawEmail.strip().toLowerCase();
        if (members.existsByTrip_IdAndUser_EmailIgnoreCase(tripId, email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This user is already a member of this trip.");
        }
        if (invites.existsByTrip_IdAndEmailAndStatus(tripId, email, TripInviteStatus.PENDING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This user has already been invited.");
        }
        if (invites.countByTrip_IdAndStatus(tripId, TripInviteStatus.PENDING) >= MAX_PENDING_INVITES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A trip can have at most " + MAX_PENDING_INVITES + " pending invites");
        }

        TripInvite invite = new TripInvite();
        invite.setTrip(trip);
        invite.setEmail(email);
        invite.setInvitedBy(actor);
        invite.setCreatedAt(Instant.now());
        invites.save(invite);

        notices.invited(invite);
        return TripInviteResponse.from(invite);
    }

    @Transactional(readOnly = true)
    public List<TripInviteResponse> getTripInvites(User actor, Long tripId) {
        access.requireOwner(tripId, actor.getId());
        return invites.findByTrip_IdOrderByCreatedAtDesc(tripId).stream().map(TripInviteResponse::from).toList();
    }

    @Transactional
    public void cancel(User actor, Long tripId, Long inviteId) {
        access.requireOwner(tripId, actor.getId());
        TripInvite invite = invites.findByIdAndTrip_IdAndStatus(inviteId, tripId, TripInviteStatus.PENDING)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invite not found"));
        invite.setStatus(TripInviteStatus.CANCELLED);
        invite.setRespondedAt(Instant.now());
    }

    @Transactional(readOnly = true)
    public List<TripInviteResponse> getMyInvites(User user) {
        String email = user.getEmail().toLowerCase();
        return invites.findByEmailAndStatusOrderByCreatedAtDesc(email, TripInviteStatus.PENDING).stream()
                .map(TripInviteResponse::from).toList();
    }

    @Transactional
    public TripInviteResponse accept(User user, Long inviteId) {
        TripInvite invite = findMyPendingInvite(user, inviteId);
        Trip trip = invite.getTrip();

        TripMember member = new TripMember();
        member.setTrip(trip);
        member.setUser(user);
        member.setRole(TripMemberRole.EDITOR);
        members.save(member);

        if (trip.getTripType() == TripType.SOLO) {
            trip.setTripType(TripType.GROUP);
            assignUnassignedItemsToOwner(trip.getId());
        }
        addToExistingItems(trip.getId(), member);
        TripInviteResponse response = respond(invite, TripInviteStatus.ACCEPTED);
        notices.accepted(invite, user);
        return response;
    }

    @Transactional
    public TripInviteResponse decline(User user, Long inviteId) {
        return respond(findMyPendingInvite(user, inviteId), TripInviteStatus.DECLINED);
    }

    private TripInvite findMyPendingInvite(User user, Long inviteId) {
        return invites.findByIdAndEmailAndStatus(inviteId, user.getEmail().toLowerCase(), TripInviteStatus.PENDING)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invite not found"));
    }

    private TripInviteResponse respond(TripInvite invite, TripInviteStatus status) {
        invite.setStatus(status);
        invite.setRespondedAt(Instant.now());
        return TripInviteResponse.from(invite);
    }

    private void addToExistingItems(Long tripId, TripMember member) {
        participants.saveAll(participantsFor(member, items.findByItinerary_Trip_IdOrderByStartDateTime(tripId)));
    }

    // Items in a solo trip have no participants; without this they would belong to nobody once the trip is a group.
    private void assignUnassignedItemsToOwner(Long tripId) {
        TripMember owner = members.findByTrip_IdAndRole(tripId, TripMemberRole.OWNER)
                .orElseThrow(() -> new IllegalStateException("Trip " + tripId + " has no owner"));
        Set<Long> assigned = Set.copyOf(participants.findAssignedItemIdsByTripId(tripId));
        participants.saveAll(participantsFor(owner, items.findByItinerary_Trip_IdOrderByStartDateTime(tripId).stream()
                .filter(item -> !assigned.contains(item.getId()))
                .toList()));
    }

    private List<ItineraryItemParticipant> participantsFor(TripMember member, List<ItineraryItem> memberItems) {
        return memberItems.stream().map(item -> {
            var participant = new ItineraryItemParticipant();
            participant.setItineraryItem(item);
            participant.setTripMember(member);
            return participant;
        }).toList();
    }
}
