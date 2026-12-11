package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripPoll;
import com.ishita.tripcoordinatorplatform.model.TripPollStatus;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class PollNotices {
    private final NotificationService notifications;

    public PollNotices(NotificationService notifications) {
        this.notifications = notifications;
    }

    public void created(TripPoll poll, List<TripMember> members) {
        Trip trip = poll.getTrip();
        String creator = poll.getCreatedBy().getUser().getDisplayName();
        for (TripMember member : members) {
            if (member.getId().equals(poll.getCreatedBy().getId())) continue;
            notifications.createIfNotThere(new NewNotification(member.getUser().getId(), trip.getId(), NotificationKind.ACTION,
                    "POLL_NEW", creator + " started a poll for " + trip.getName(), "Have a look and vote.",
                    "/trips/" + trip.getId(), "poll-new:" + poll.getId(), false, true));
        }
    }

    public void tied(TripPoll poll) {
        Trip trip = poll.getTrip();
        notifications.createIfNotThere(new NewNotification(poll.getCreatedBy().getUser().getId(), trip.getId(),
                NotificationKind.ACTION, "POLL_TIED", "Your poll for " + trip.getName() + " is tied", "Pick one of the tied places.",
                "/trips/" + trip.getId(), "poll-tied:" + poll.getId(), false, true));
    }

    public void closed(TripPoll poll, List<TripMember> members, Set<Long> votedNone) {
        Trip trip = poll.getTrip();
        String result;
        if (poll.getStatus() == TripPollStatus.ADDED) {
            result = "The winner was added to the plan.";
        } else if (poll.getStatus() == TripPollStatus.NOT_ADDED) {
            result = "Nothing was added. " + poll.getNotAddedReason();
        } else {
            result = "There was no winner.";
        }
        for (TripMember member : members) {
            boolean leftOut = poll.getStatus() == TripPollStatus.ADDED && votedNone.contains(member.getId());
            String body = leftOut ? "The group is going without you. You can join from the Group tab." : result;
            notifications.createIfNotThere(new NewNotification(member.getUser().getId(), trip.getId(), NotificationKind.INFO,
                    "POLL_CLOSED", "A poll for " + trip.getName() + " has closed", body,
                    "/trips/" + trip.getId(), "poll-closed:" + poll.getId(), false, true));
        }
    }
}
