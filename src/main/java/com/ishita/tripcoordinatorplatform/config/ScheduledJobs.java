package com.ishita.tripcoordinatorplatform.config;

import com.ishita.tripcoordinatorplatform.service.SharedPlanChanges;
import com.ishita.tripcoordinatorplatform.service.TripPollService;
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
public class ScheduledJobs {
    private final TripPollService polls;
    private final SharedPlanChanges changes;

    public ScheduledJobs(TripPollService polls, SharedPlanChanges changes) {
        this.polls = polls;
        this.changes = changes;
    }

    @Scheduled(fixedDelayString = "${app.polls.close-delay-ms:60000}", initialDelayString = "${app.polls.close-delay-ms:60000}")
    public void closeDuePolls() {
        polls.closeDuePolls();
    }

    @Scheduled(fixedDelayString = "${app.plan-updates.send-delay-ms:30000}", initialDelayString = "${app.plan-updates.send-delay-ms:30000}")
    public void sendDueChanges() {
        changes.sendDueChanges();
    }
}
