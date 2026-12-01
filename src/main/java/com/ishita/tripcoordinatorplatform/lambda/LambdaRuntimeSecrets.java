package com.ishita.tripcoordinatorplatform.lambda;

import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets;
import com.ishita.tripcoordinatorplatform.config.RuntimeSecrets.Secret;
import java.util.List;
import java.util.Map;

// VAPID_SECRET_ARN is optional; without it the worker saves inbox messages but cannot push them.
final class LambdaRuntimeSecrets {
    static Map<String, Object> loadFromEnvironment() {
        return RuntimeSecrets.load(null, List.of(
                Secret.database(System.getenv("RDS_SECRET_ARN")),
                Secret.openAi(System.getenv("OPENAI_SECRET_ARN")),
                Secret.pushKey(System.getenv("VAPID_SECRET_ARN"), true)));
    }
}
