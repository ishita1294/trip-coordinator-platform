package com.ishita.tripcoordinatorplatform.notification;

/**
 * Everything needed to create one inbox message.
 *
 * @param title     cut to 255 characters, ending with "…", if longer
 * @param dedupeKey a name for "this exact message" (for example "document-ready:42"); a user gets only one message per key
 * @param urgent    urgent messages (such as "leave now") ignore quiet hours and are pushed with high priority
 * @param skipQuietHours show immediately even when not urgent, for replies to something a person just did
 * @param link      a path inside the app, such as "/trips/7/documents/42"
 */
public record NewNotification(Long userId, Long tripId, NotificationKind kind, String type, String title, String body,
                              String link, String dedupeKey, boolean urgent, boolean skipQuietHours) {

    private static final int TITLE_LIMIT = 255;

    public NewNotification {
        if (title.length() > TITLE_LIMIT) {
            title = title.substring(0, TITLE_LIMIT - 1) + "…";
        }
    }

    public NewNotification(Long userId, Long tripId, NotificationKind kind, String type, String title, String body,
                           String link, String dedupeKey, boolean urgent) {
        this(userId, tripId, kind, type, title, body, link, dedupeKey, urgent, urgent);
    }
}
