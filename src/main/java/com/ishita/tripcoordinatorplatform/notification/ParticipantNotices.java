package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemParticipant;
import com.ishita.tripcoordinatorplatform.model.User;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class ParticipantNotices {
    private static final DateTimeFormatter DAY_AND_TIME = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH);

    private final NotificationService notifications;

    public ParticipantNotices(NotificationService notifications) {
        this.notifications = notifications;
    }

    public void added(User adder, ItineraryItemParticipant participant) {
        User added = participant.getTripMember().getUser();
        if (added.getId().equals(adder.getId())) return;
        ItineraryItem item = participant.getItineraryItem();
        Long tripId = item.getItinerary().getTrip().getId();
        notifications.createIfNotThere(new NewNotification(added.getId(), tripId, NotificationKind.INFO, "ADDED_TO_PLAN",
                adder.getDisplayName() + " added you to " + planName(item), "", "/trips/" + tripId,
                "added-to-plan:" + item.getId() + ":" + participant.getTripMember().getId(), false, true));
    }

    // Explore stops are saved under a label; a Google place name must never be stored in a notification.
    private static String planName(ItineraryItem item) {
        if (ExplorePlanService.STOP_LABEL.equals(item.getTitle()))
            return "a plan on " + DAY_AND_TIME.format(item.getStartDateTime());
        return item.getTitle();
    }
}
