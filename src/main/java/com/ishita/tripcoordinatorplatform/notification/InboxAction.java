package com.ishita.tripcoordinatorplatform.notification;

/** The type and link open the same places a notification does. */
public record InboxAction(String type, Long tripId, String title, String link) {
}
