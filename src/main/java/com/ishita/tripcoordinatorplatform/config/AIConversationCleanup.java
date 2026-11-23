package com.ishita.tripcoordinatorplatform.config;

import org.springframework.context.annotation.Profile;
import com.ishita.tripcoordinatorplatform.service.AIConversationService;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Removes expired assistant history in small batches. Each run rechecks activity under a database lock. */
@Profile("!document-worker")
@Configuration
@EnableScheduling
public class AIConversationCleanup {
    private final AIConversationService conversations;
    public AIConversationCleanup(AIConversationService conversations){this.conversations=conversations;}
    @Scheduled(fixedDelayString="${app.ai.assistant.cleanup-delay-ms:60000}",
            initialDelayString="${app.ai.assistant.cleanup-delay-ms:60000}")
    public void deleteExpired(){conversations.deleteExpiredBatch();}
}
