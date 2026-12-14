package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.model.TripProposal;
import com.ishita.tripcoordinatorplatform.model.TripProposalStatus;
import org.springframework.stereotype.Component;

import java.util.List;

// No proposal titles in messages: a title can be a place name and notifications are stored.
@Component
public class ProposalNotices {
    private final UpdateEvents events;

    public ProposalNotices(UpdateEvents events) {
        this.events = events;
    }

    public void proposed(TripProposal proposal, List<TripMember> members) {
        Trip trip = proposal.getTrip();
        String proposer = proposal.getProposedBy().getUser().getDisplayName();
        for (TripMember member : members) {
            if (member.getId().equals(proposal.getProposedBy().getId())) continue;
            events.publish(new NewNotification(member.getUser().getId(), trip.getId(), NotificationKind.ACTION,
                    "PROPOSAL_NEW", proposer + " proposed a plan for " + trip.getName(), "Have a look and vote.",
                    "/trips/" + trip.getId(), "proposal-new:" + proposal.getId(), false, true));
        }
    }

    // Goes to the owner, who is the one who can agree or decline. It is sent again on later votes, and the dedupe key keeps it to one.
    public void everyoneVoted(TripProposal proposal, List<TripMember> members) {
        Trip trip = proposal.getTrip();
        for (TripMember member : members) {
            if (member.getRole() != TripMemberRole.OWNER) continue;
            events.publish(new NewNotification(member.getUser().getId(), trip.getId(), NotificationKind.ACTION,
                    "PROPOSAL_VOTED", "Everyone has voted on the proposed plan for " + trip.getName(), "Time to decide.",
                    "/trips/" + trip.getId(), "proposal-voted:" + proposal.getId(), false, true));
        }
    }

    public void decided(TripProposal proposal, List<TripMember> members) {
        Trip trip = proposal.getTrip();
        boolean agreed = proposal.getStatus() == TripProposalStatus.AGREED;
        for (TripMember member : members) {
            if (member.getRole() == TripMemberRole.OWNER) continue;
            events.publish(new NewNotification(member.getUser().getId(), trip.getId(), NotificationKind.INFO,
                    agreed ? "PROPOSAL_AGREED" : "PROPOSAL_DECLINED",
                    agreed ? "A proposed plan for " + trip.getName() + " was agreed"
                            : "A proposed plan for " + trip.getName() + " was declined",
                    "", "/trips/" + trip.getId(),
                    (agreed ? "proposal-agreed:" : "proposal-declined:") + proposal.getId(), false, true));
        }
    }
}
