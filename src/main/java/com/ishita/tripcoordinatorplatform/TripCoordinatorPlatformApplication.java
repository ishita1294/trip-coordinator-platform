package com.ishita.tripcoordinatorplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets;
import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets.Secret;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class TripCoordinatorPlatformApplication {

    public static void main(String[] args) {
        var application = new SpringApplication(TripCoordinatorPlatformApplication.class);
        application.addInitializers(context -> {
            var environment = context.getEnvironment();
            if (environment.getProperty("app.runtime-secrets.enabled", Boolean.class, false)) {
                var wanted = new ArrayList<>(List.of(
                        Secret.database(environment.getProperty("app.runtime-secrets.rds-secret-arn")),
                        Secret.openAi(environment.getProperty("app.runtime-secrets.openai-secret-arn"))));
                if (environment.getProperty("app.explore.google.enabled", Boolean.class, false))
                    wanted.add(Secret.googleMaps(environment.getRequiredProperty("app.runtime-secrets.google-secret-arn")));
                var secrets = RuntimeSecrets.load(environment.getProperty("app.runtime-secrets.region"), wanted);
                environment.getPropertySources().addFirst(new MapPropertySource("runtimeSecrets", secrets));
            }
        });
        application.run(args);
    }

}
