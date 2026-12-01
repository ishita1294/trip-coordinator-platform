package com.ishita.tripcoordinatorplatform.notification;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WebPushSender {
    private static final Logger log = LoggerFactory.getLogger(WebPushSender.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PushSubscriptionRepository subscriptions;
    private final WebPushTransport transport;
    private final VapidKeys keys;

    public WebPushSender(PushSubscriptionRepository subscriptions, WebPushTransport transport, VapidKeys keys) {
        this.subscriptions = subscriptions;
        this.transport = transport;
        this.keys = keys;
    }

    // Messages with the same tag replace each other on screen.
    public record Message(String title, String body, String link, String tag, boolean urgent) {
    }

    public String publicKey() {
        return keys.publicKey();
    }

    public void send(Long userId, Message message) {
        if (!keys.isComplete()) return;
        try {
            var fields = Map.of("title", message.title(), "body", message.body(), "link", message.link(), "tag", message.tag());
            String payload = JSON.writeValueAsString(fields);
            for (var subscription : subscriptions.findByUserId(userId)) sendOne(subscription, payload, message.urgent());
        } catch (RuntimeException problem) {
            log.warn("Could not send push messages to user {}", userId, problem);
        }
    }

    private void sendOne(PushSubscription subscription, String payload, boolean urgent) {
        if (!PushSubscriptions.isAllowedEndpoint(subscription.getEndpoint())) {
            subscriptions.deleteBySubscriptionId(subscription.getId());
            return;
        }
        try {
            int status = transport.send(subscription, payload, urgent);
            if (status == 404 || status == 410) subscriptions.deleteBySubscriptionId(subscription.getId());
            else if (status < 200 || status >= 300)
                log.warn("Push service answered {} for subscription {}", status, subscription.getId());
        } catch (Exception problem) {
            log.warn("Could not send a push message to subscription {}", subscription.getId(), problem);
        }
    }
}
