package com.ishita.tripcoordinatorplatform.notification;

import java.util.List;

/** One page of the inbox. Pass {@code nextCursor} back as "before" to get the next, older page; it is null on the last page. */
public record NotificationPage(List<NotificationResponse> items, String nextCursor) {
}
