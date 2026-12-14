package com.ishita.tripcoordinatorplatform.config;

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
public class TripPollCloser {
    private final TripPollService polls;

    public TripPollCloser(TripPollService polls) {
        this.polls = polls;
    }

    @Scheduled(fixedDelayString = "${app.polls.close-delay-ms:60000}", initialDelayString = "${app.polls.close-delay-ms:60000}")
    public void closeDuePolls() {
        polls.closeDuePolls();
    }
}
