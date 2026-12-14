package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.ItineraryConflict;
import com.ishita.tripcoordinatorplatform.model.ItineraryConflictStatus;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripInviteStatus;
import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.model.TripPollStatus;
import com.ishita.tripcoordinatorplatform.model.TripProposalStatus;
import com.ishita.tripcoordinatorplatform.model.User;
import com.ishita.tripcoordinatorplatform.repository.ItineraryConflictRepository;
import com.ishita.tripcoordinatorplatform.repository.TripInviteRepository;
import com.ishita.tripcoordinatorplatform.repository.TripPollRepository;
import com.ishita.tripcoordinatorplatform.repository.TripProposalRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The Actions tab. Worked out from how things are now, so an action is gone as soon as it's done. */
@Service
public class InboxActionsService {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    private final TripInviteRepository invites;
    private final TripPollRepository polls;
    private final TripProposalRepository proposals;
    private final ItineraryConflictRepository conflicts;
    private final TripTimeZone tripTimeZone;
    private final Clock clock;

    public InboxActionsService(TripInviteRepository invites, TripPollRepository polls, TripProposalRepository proposals,
                               ItineraryConflictRepository conflicts, TripTimeZone tripTimeZone, ObjectProvider<Clock> clock) {
        this.invites = invites;
        this.polls = polls;
        this.proposals = proposals;
        this.conflicts = conflicts;
        this.tripTimeZone = tripTimeZone;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true)
    public List<InboxAction> waitingOn(User user) {
        Instant now = clock.instant();
        List<InboxAction> actions = new ArrayList<>();
        for (var invite : invites.findByEmailAndStatusOrderByCreatedAtDesc(user.getEmail().toLowerCase(), TripInviteStatus.PENDING)) {
            Trip trip = invite.getTrip();
            actions.add(new InboxAction("TRIP_INVITE", trip.getId(), "Answer your invite to " + trip.getName(), "/invites"));
        }
        for (var poll : polls.findByCreatedBy_User_IdAndStatusAndWindowStartsAtAfter(user.getId(), TripPollStatus.TIED, now)) {
            actions.add(action("POLL_TIED", poll.getTrip(), "Pick a winner for your tied poll in " + poll.getTrip().getName()));
        }
        for (var poll : polls.findNotVotedOn(user.getId(), TripPollStatus.OPEN, now)) {
            actions.add(action("POLL_NEW", poll.getTrip(), "Vote on a poll for " + poll.getTrip().getName()));
        }
        for (var proposal : proposals.findNotVotedOn(user.getId(), TripProposalStatus.OPEN)) {
            actions.add(action("PROPOSAL_NEW", proposal.getTrip(), "Vote on a proposed plan for " + proposal.getTrip().getName()));
        }
        for (var proposal : proposals.findVotedOnByEveryone(user.getId(), TripMemberRole.OWNER, TripProposalStatus.OPEN)) {
            actions.add(action("PROPOSAL_VOTED", proposal.getTrip(), "Decide on a proposed plan for " + proposal.getTrip().getName()));
        }
        actions.addAll(clashes(user.getId(), now));
        return actions;
    }

    private List<InboxAction> clashes(Long userId, Instant now) {
        List<InboxAction> actions = new ArrayList<>();
        for (ItineraryConflict conflict : conflicts.findByTripMember_User_IdAndStatus(userId, ItineraryConflictStatus.OPEN)) {
            Trip trip = conflict.getTripMember().getTrip();
            ItineraryItem first = conflict.getFirstItem();
            ItineraryItem second = conflict.getSecondItem();
            if (isOver(first, trip.getId(), now) || isOver(second, trip.getId(), now)) continue;
            LocalDateTime overlapStart = first.getStartDateTime().isAfter(second.getStartDateTime())
                    ? first.getStartDateTime() : second.getStartDateTime();
            actions.add(new InboxAction("PLAN_CLASH", trip.getId(),
                    "Fix a clash on " + DAY.format(overlapStart) + " at " + TIME.format(overlapStart) + " in " + trip.getName(),
                    "/trips/" + trip.getId() + "/itinerary?day=" + overlapStart.toLocalDate()));
        }
        return actions;
    }

    private static InboxAction action(String type, Trip trip, String title) {
        return new InboxAction(type, trip.getId(), title, "/trips/" + trip.getId());
    }

    private boolean isOver(ItineraryItem item, Long tripId, Instant now) {
        ZoneId zone = item.getTimeZone() != null
                ? ZoneId.of(item.getTimeZone())
                : tripTimeZone.at(tripId, now).orElse(ZoneOffset.UTC);
        LocalDateTime end = item.getEndDateTime() != null ? item.getEndDateTime() : item.getStartDateTime();
        return !end.atZone(zone).toInstant().isAfter(now);
    }
}
