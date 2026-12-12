package com.ishita.tripcoordinatorplatform.notification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.updates.execution-mode", havingValue = "LOCAL", matchIfMissing = true)
public class LocalUpdateEvents implements UpdateEvents {
    private final NotificationService notifications;

    public LocalUpdateEvents(NotificationService notifications) {
        this.notifications = notifications;
    }

    @Override
    public void publish(NewNotification notification) {
        notifications.createIfNotThere(notification);
    }
}
