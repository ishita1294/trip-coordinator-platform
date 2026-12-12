package com.ishita.tripcoordinatorplatform.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

@Profile("!document-worker")
@Component
@ConditionalOnProperty(name = "app.updates.execution-mode", havingValue = "AWS")
public class NotificationOutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxPublisher.class);

    private final NotificationOutboxRepository outbox;
    private final SqsClient sqsClient;
    private final String queueUrl;

    public NotificationOutboxPublisher(NotificationOutboxRepository outbox,
                                       @Qualifier("updatesSqsClient") SqsClient sqsClient,
                                       @Value("${app.updates.sqs.queue-url}") String queueUrl) {
        this.outbox = outbox;
        this.sqsClient = sqsClient;
        this.queueUrl = queueUrl;
    }

    @Scheduled(fixedDelayString = "${app.updates.publisher.delay-ms:2000}")
    public void publishPending() {
        try {
            for (NotificationOutbox entry : outbox.findTop20ByOrderById()) {
                sqsClient.sendMessage(SendMessageRequest.builder()
                        .queueUrl(queueUrl)
                        .messageBody(entry.getPayload())
                        .build());
                // A row sent twice, because the delete failed, is harmless: the dedupe key stops a second notification.
                outbox.delete(entry);
            }
        } catch (RuntimeException exception) {
            log.warn("Failed to publish notification outbox rows ({}: {}); retrying on a later run",
                    exception.getClass().getSimpleName(), exception.getMessage());
        }
    }
}
