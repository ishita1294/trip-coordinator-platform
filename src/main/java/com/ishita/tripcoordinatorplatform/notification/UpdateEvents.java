package com.ishita.tripcoordinatorplatform.notification;

/**
 * Group activity (plans, polls, proposals and mentions) goes through here, so that on AWS it can be created off a queue.
 * Reminders and document notices are created directly.
 */
public interface UpdateEvents {
    void publish(NewNotification notification);
}
