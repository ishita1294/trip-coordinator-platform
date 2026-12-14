package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripPoll;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

// The note itself is never quoted: it can name a place and notifications are stored.
@Component
public class MentionNotices {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

    private final UpdateEvents events;

    public MentionNotices(UpdateEvents events) {
        this.events = events;
    }

    public void inPlanNote(ItineraryItem item, TripMember author, List<TripMember> mentioned) {
        if (mentioned.isEmpty()) return;
        Trip trip = author.getTrip();
        String body = "In a note on a plan on " + DAY.format(item.getStartDateTime()) + " in " + trip.getName() + ".";
        String link = "/trips/" + trip.getId() + "/itinerary/items/" + item.getId() + "?day=" + item.getStartDateTime().toLocalDate();
        send(author, mentioned, "PLAN_MENTION", body, link, "mention-plan:" + item.getId() + ":" + Integer.toHexString(item.getMemberNote().hashCode()));
    }

    public void inPollNote(TripPoll poll, List<TripMember> mentioned) {
        Trip trip = poll.getTrip();
        send(poll.getCreatedBy(), mentioned, "POLL_MENTION", "In a note on a poll for " + trip.getName() + ".",
                "/trips/" + trip.getId() + "/polls/" + poll.getId(), "mention-poll:" + poll.getId());
    }

    private void send(TripMember author, List<TripMember> mentioned, String type, String body, String link, String key) {
        Long tripId = author.getTrip().getId();
        String title = author.getUser().getDisplayName() + " mentioned you";
        for (TripMember member : mentioned) {
            events.publish(new NewNotification(member.getUser().getId(), tripId, NotificationKind.MENTION,
                    type, title, body, link, key, false, true));
        }
    }
}
