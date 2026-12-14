package com.ishita.tripcoordinatorplatform.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.ishita.tripcoordinatorplatform.service.SharedPlanChanges;
import com.ishita.tripcoordinatorplatform.service.TripPollService;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Map;

/** Does the work of the in-app timers when deployed. Each schedule sends {"job": "polls"} or {"job": "plan-updates"}. */
public class DueUpdatesHandler implements RequestHandler<Map<String, String>, Void> {
    private TripPollService polls;
    private SharedPlanChanges planChanges;

    public DueUpdatesHandler() {
    }

    DueUpdatesHandler(TripPollService polls, SharedPlanChanges planChanges) {
        this.polls = polls;
        this.planChanges = planChanges;
    }

    @Override
    public Void handleRequest(Map<String, String> event, Context context) {
        if (polls == null) startApp();
        String job = String.valueOf(event.get("job"));
        int failed = switch (job) {
            case "polls" -> polls.closeDuePolls();
            case "plan-updates" -> planChanges.sendDueChanges();
            default -> throw new IllegalArgumentException("The event needs a \"job\" of polls or plan-updates, not " + job);
        };
        // Every due item was tried first; failing here lets a Lambda error alarm fire and the next run retry.
        if (failed > 0) throw new IllegalStateException(failed + " due items failed in job " + job);
        return null;
    }

    private synchronized void startApp() {
        if (polls != null) return;
        ConfigurableApplicationContext app = UpdatesLambdaApp.start();
        this.planChanges = app.getBean(SharedPlanChanges.class);
        this.polls = app.getBean(TripPollService.class);
    }
}
