package com.ishita.tripcoordinatorplatform.config;

import com.ishita.tripcoordinatorplatform.service.SharedPlanChanges;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Profile("!document-worker")
@ConditionalOnProperty(name = "app.updates.execution-mode", havingValue = "LOCAL", matchIfMissing = true)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Configuration
@EnableScheduling
public class PlanChangeSender {
    private final SharedPlanChanges changes;

    public PlanChangeSender(SharedPlanChanges changes) {
        this.changes = changes;
    }

    @Scheduled(fixedDelayString = "${app.plan-updates.send-delay-ms:30000}", initialDelayString = "${app.plan-updates.send-delay-ms:30000}")
    public void sendDueChanges() {
        changes.sendDueChanges();
    }
}
