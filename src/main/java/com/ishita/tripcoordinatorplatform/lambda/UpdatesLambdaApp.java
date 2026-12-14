package com.ishita.tripcoordinatorplatform.lambda;

import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets;
import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets.Secret;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.HashMap;
import java.util.List;

final class UpdatesLambdaApp {

    static ConfigurableApplicationContext start() {
        var settings = new HashMap<>(RuntimeSecrets.load(null, List.of(Secret.database(System.getenv("RDS_SECRET_ARN")))));
        settings.put("app.ai.openai.api-key", "unused");
        // These Lambdas are what the queue and the schedules lead to, so they write notifications directly.
        settings.put("app.updates.execution-mode", "LOCAL");
        SpringApplication application = DocumentProcessingLambdaHandler.application();
        application.addInitializers(context -> context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("updatesSettings", settings)));
        return application.run();
    }
}
