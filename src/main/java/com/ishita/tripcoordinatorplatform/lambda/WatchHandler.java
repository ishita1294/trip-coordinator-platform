package com.ishita.tripcoordinatorplatform.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets;
import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets.Secret;
import com.ishita.tripcoordinatorplatform.notification.TimeBasedReminders;
import com.ishita.tripcoordinatorplatform.notification.WatchSettings;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

public class WatchHandler implements RequestHandler<Map<String, Object>, String> {
    private static final Logger log = LoggerFactory.getLogger(WatchHandler.class);

    private WatchSettings settings;
    private TimeBasedReminders reminders;
    private final Clock clock;

    // The app starts on the first call and is reused while the function stays warm.
    public WatchHandler() {
        this(null, null, Clock.systemUTC());
    }

    // Tests pass the pieces in so no app or database starts.
    WatchHandler(WatchSettings settings, TimeBasedReminders reminders, Clock clock) {
        this.settings = settings;
        this.reminders = reminders;
        this.clock = clock;
    }

    @Override
    public String handleRequest(Map<String, Object> event, Context context) {
        if (reminders == null) startApp();
        if (!settings.enabled()) {
            log.info("Watch run skipped: watch.enabled is off");
            return "disabled";
        }
        int created = reminders.sweep(clock.instant());
        log.info("Watch run finished: {} new messages", created);
        return "created " + created;
    }

    private synchronized void startApp() {
        if (reminders != null) return;
        var secrets = new HashMap<>(RuntimeSecrets.load(null, List.of(
                Secret.database(System.getenv("RDS_SECRET_ARN")),
                Secret.pushKey(System.getenv("VAPID_SECRET_ARN"), false))));
        secrets.put("app.ai.openai.api-key", "unused");
        SpringApplication application = DocumentProcessingLambdaHandler.application();
        application.addInitializers(context -> context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("watchSecrets", secrets)));
        ConfigurableApplicationContext app = application.run();
        this.settings = app.getBean(WatchSettings.class);
        this.reminders = app.getBean(TimeBasedReminders.class);
    }
}
