package com.ishita.tripcoordinatorplatform.config;

import com.ishita.tripcoordinatorplatform.model.TripPoll;
import com.ishita.tripcoordinatorplatform.service.TripPollService;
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
public class TripPollCloser {
    private static final Logger log = LoggerFactory.getLogger(TripPollCloser.class);

    private final TripPollService polls;

    public TripPollCloser(TripPollService polls) {
        this.polls = polls;
    }

    @Scheduled(fixedDelayString = "${app.polls.close-delay-ms:60000}", initialDelayString = "${app.polls.close-delay-ms:60000}")
    public void closeDuePolls() {
        for (TripPoll poll : polls.findDue()) {
            try {
                polls.closeIfDue(poll.getTrip().getId(), poll.getId());
            } catch (RuntimeException problem) {
                log.warn("Could not close poll {}", poll.getId(), problem);
            }
        }
    }
}
