package com.ishita.tripcoordinatorplatform.notification;

/**
 * How a message in the Updates inbox is shown to the person.
 * INFO is plain news, MENTION is "someone mentioned you", and ACTION is something the person still has to do.
 */
public enum NotificationKind {
    INFO,
    MENTION,
    ACTION
}
