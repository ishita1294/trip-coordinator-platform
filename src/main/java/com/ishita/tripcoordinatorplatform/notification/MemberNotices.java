package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import org.springframework.stereotype.Component;

@Component
public class MemberNotices {
    private final NotificationService notifications;

    public MemberNotices(NotificationService notifications) {
        this.notifications = notifications;
    }

    public void left(TripMember member, TripMember owner) {
        Trip trip = member.getTrip();
        notifications.createIfNotThere(new NewNotification(owner.getUser().getId(), trip.getId(), NotificationKind.INFO,
                "MEMBER_LEFT", member.getUser().getDisplayName() + " left " + trip.getName(), "", "/trips/" + trip.getId(),
                "member-left:" + member.getId(), false, true));
    }

    public void removed(TripMember member) {
        Trip trip = member.getTrip();
        notifications.createIfNotThere(new NewNotification(member.getUser().getId(), trip.getId(), NotificationKind.INFO,
                "MEMBER_REMOVED", "You were removed from " + trip.getName(), "", "/",
                "member-removed:" + member.getId(), false, true));
    }
}
