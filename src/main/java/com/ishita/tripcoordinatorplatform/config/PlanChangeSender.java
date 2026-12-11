package com.ishita.tripcoordinatorplatform.config;

import com.ishita.tripcoordinatorplatform.model.PendingPlanChange;
import com.ishita.tripcoordinatorplatform.service.SharedPlanChanges;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Profile("!document-worker")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Configuration
@EnableScheduling
public class PlanChangeSender {
    private static final Logger log = LoggerFactory.getLogger(PlanChangeSender.class);

    private final SharedPlanChanges changes;

    public PlanChangeSender(SharedPlanChanges changes) {
        this.changes = changes;
    }

    @Scheduled(fixedDelayString = "${app.plan-updates.send-delay-ms:30000}", initialDelayString = "${app.plan-updates.send-delay-ms:30000}")
    public void sendDueChanges() {
        for (PendingPlanChange change : changes.findDue()) {
            try {
                changes.sendIfDue(change.getItemId());
            } catch (RuntimeException problem) {
                log.warn("Could not send the update for plan {}", change.getItemId(), problem);
            }
        }
    }
}
