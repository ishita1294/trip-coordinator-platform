package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.TripInvite;
import com.ishita.tripcoordinatorplatform.model.User;
import com.ishita.tripcoordinatorplatform.repository.UserRepository;
import org.springframework.stereotype.Component;

@Component
public class InviteNotices {
    private final NotificationService notifications;
    private final UserRepository users;

    public InviteNotices(NotificationService notifications, UserRepository users) {
        this.notifications = notifications;
        this.users = users;
    }

    public void invited(TripInvite invite) {
        var invitee = users.findByEmailIgnoreCase(invite.getEmail());
        if (invitee.isPresent()) notifications.createIfNotThere(invitedMessage(invite, invitee.get()));
    }

    public void accepted(TripInvite invite, User invitee) {
        notifications.createIfNotThere(acceptedMessage(invite, invitee));
    }

    private static NewNotification invitedMessage(TripInvite invite, User invitee) {
        var trip = invite.getTrip();
        return new NewNotification(invitee.getId(), trip.getId(), NotificationKind.ACTION, "TRIP_INVITE",
                "You're invited to " + trip.getName(), "", "/invites", "trip-invite:" + invite.getId(), false, true);
    }

    private static NewNotification acceptedMessage(TripInvite invite, User invitee) {
        var trip = invite.getTrip();
        return new NewNotification(invite.getInvitedBy().getId(), trip.getId(), NotificationKind.INFO,
                "TRIP_INVITE_ACCEPTED", invitee.getName() + " joined " + trip.getName(), "", "/trips/" + trip.getId(),
                "trip-invite-accepted:" + invite.getId(), false, true);
    }
}
