package com.ishita.tripcoordinatorplatform.notification;

/**
 * Everything needed to create one inbox message.
 *
 * @param dedupeKey a name for "this exact message" (for example "document-ready:42"); a user gets only one message per key
 * @param urgent    urgent messages (such as "leave now") ignore quiet hours
 * @param link      a path inside the app, such as "/trips/7/documents/42"
 */
public record NewNotification(Long userId, Long tripId, NotificationKind kind, String type, String title, String body,
                              String link, String dedupeKey, boolean urgent) {
}
