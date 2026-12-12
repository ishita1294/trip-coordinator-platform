package com.ishita.tripcoordinatorplatform.notification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

@Component
@ConditionalOnProperty(name = "app.updates.execution-mode", havingValue = "AWS")
public class OutboxUpdateEvents implements UpdateEvents {
    private final NotificationOutboxRepository outbox;
    private final JsonMapper mapper;

    public OutboxUpdateEvents(NotificationOutboxRepository outbox, JsonMapper mapper) {
        this.outbox = outbox;
        this.mapper = mapper;
    }

    @Override
    public void publish(NewNotification notification) {
        outbox.save(new NotificationOutbox(mapper.writeValueAsString(notification), Instant.now()));
    }
}
