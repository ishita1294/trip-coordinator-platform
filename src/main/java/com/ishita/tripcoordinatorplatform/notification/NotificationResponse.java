package com.ishita.tripcoordinatorplatform.notification;

import java.time.Instant;

/** One inbox message as the screen receives it. "Shown at" is when it became visible (after any quiet-hours wait). */
public record NotificationResponse(Long id, NotificationKind kind, String type, String title, String body, String link,
                                   Long tripId, Instant shownAt, Instant readAt, Instant doneAt) {

    static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.getId(), n.getKind(), n.getType(), n.getTitle(), n.getBody(), n.getLink(),
                n.getTripId(), n.getDeliverAfter(), n.getReadAt(), n.getDoneAt());
    }
}
