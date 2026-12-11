package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.PendingPlanChange;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

@Component
public class PlanNotices {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    // Leaves room for the rest of a title in its 255 characters.
    private static final int LONGEST_TRIP_NAME = 200;

    private final NotificationService notifications;

    public PlanNotices(NotificationService notifications) {
        this.notifications = notifications;
    }

    public void added(PendingPlanChange change, ItineraryItem item, List<TripMember> members) {
        String body = planOn(item.getTitle(), item.getStartDateTime()) + " was added.";
        for (TripMember member : members) {
            send(change, member, "PLAN_ADDED", "A shared plan was added to " + tripName(change), body, item.getStartDateTime());
        }
    }

    public void moved(PendingPlanChange change, ItineraryItem item, List<TripMember> members) {
        String body;
        if (change.timeChanged(item)) {
            LocalDateTime start = item.getStartDateTime();
            String newTime = times(start, item.getEndDateTime());
            if (!start.toLocalDate().equals(change.getOldStart().toLocalDate())) {
                newTime = DAY.format(start) + ", " + newTime;
            }
            body = planOn(item.getTitle(), change.getOldStart())
                    + " moved from " + times(change.getOldStart(), change.getOldEnd()) + " to " + newTime + ".";
            if (change.timeZoneChanged(item)) {
                body += " The time zone changed.";
            }
            if (change.placeChanged(item)) {
                body += " The place changed.";
            }
        } else if (change.timeZoneChanged(item)) {
            body = planOn(item.getTitle(), item.getStartDateTime()) + " has a new time zone.";
            if (change.placeChanged(item)) {
                body += " The place changed.";
            }
        } else {
            body = planOn(item.getTitle(), item.getStartDateTime()) + " has a new place.";
        }
        for (TripMember member : members) {
            send(change, member, "PLAN_MOVED", "A shared plan changed in " + tripName(change), body, item.getStartDateTime());
        }
    }

    public void removed(PendingPlanChange change, List<TripMember> members) {
        String body = planOn(change.getOldTitle(), change.getOldStart()) + " was removed.";
        for (TripMember member : members) {
            send(change, member, "PLAN_REMOVED", "A shared plan was removed from " + tripName(change), body, change.getOldStart());
        }
    }

    public void clash(PendingPlanChange change, ItineraryItem item, TripMember member, List<ItineraryItem> overlapped) {
        String own = overlapped.stream().map(PlanNotices::ownPlan).collect(Collectors.joining(" and your "));
        send(change, member, "PLAN_CLASH", "A shared plan now clashes with yours in " + tripName(change),
                "It now overlaps your " + own + ".", item.getStartDateTime());
    }

    private void send(PendingPlanChange change, TripMember member, String type, String title, String body, LocalDateTime day) {
        Long tripId = change.getTrip().getId();
        String key = (type.equals("PLAN_CLASH") ? "plan-clash:" : "plan-change:") + change.getId();
        notifications.createIfNotThere(new NewNotification(member.getUser().getId(), tripId, NotificationKind.INFO, type,
                title, body, "/trips/" + tripId + "/itinerary?day=" + day.toLocalDate(), key, false));
    }

    private static String tripName(PendingPlanChange change) {
        String name = change.getTrip().getName();
        return name.length() > LONGEST_TRIP_NAME ? name.substring(0, LONGEST_TRIP_NAME) + "…" : name;
    }

    // Explore stops are saved under a label; a Google place name must never be stored in a notification.
    private static String planOn(String title, LocalDateTime start) {
        String name = ExplorePlanService.STOP_LABEL.equals(title) ? "A shared plan" : title;
        return name + " on " + DAY.format(start);
    }

    private static String ownPlan(ItineraryItem plan) {
        String description = times(plan.getStartDateTime(), plan.getEndDateTime()) + " plan";
        if (ExplorePlanService.STOP_LABEL.equals(plan.getTitle())) return description;
        return description + " (" + plan.getTitle() + ")";
    }

    private static String times(LocalDateTime start, LocalDateTime end) {
        if (end == null) return TIME.format(start);
        String endText = TIME.format(end);
        if (!end.toLocalDate().equals(start.toLocalDate())) {
            endText = DAY.format(end) + ", " + endText;
        }
        return TIME.format(start) + "–" + endText;
    }
}
