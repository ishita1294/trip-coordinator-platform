package com.ishita.tripcoordinatorplatform.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.ishita.tripcoordinatorplatform.notification.NewNotification;
import com.ishita.tripcoordinatorplatform.notification.NotificationService;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

public class NotificationEventsHandler implements RequestHandler<SQSEvent, Void> {
    private NotificationService notifications;
    private JsonMapper mapper;

    public NotificationEventsHandler() {
    }

    NotificationEventsHandler(NotificationService notifications, JsonMapper mapper) {
        this.notifications = notifications;
        this.mapper = mapper;
    }

    @Override
    public Void handleRequest(SQSEvent event, Context context) {
        if (notifications == null) startApp();
        // A failure retries the whole batch; messages already saved are skipped by their dedupe key.
        for (var record : event.getRecords()) {
            notifications.createIfNotThere(mapper.readValue(record.getBody(), NewNotification.class));
        }
        return null;
    }

    private synchronized void startApp() {
        if (notifications != null) return;
        ConfigurableApplicationContext app = UpdatesLambdaApp.start();
        this.mapper = app.getBean(JsonMapper.class);
        this.notifications = app.getBean(NotificationService.class);
    }
}
