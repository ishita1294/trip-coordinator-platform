package com.ishita.tripcoordinatorplatform.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Loads runtime secrets into memory before application clients are created. */
public final class RuntimeSecrets {
    private static final Logger LOG = LoggerFactory.getLogger(RuntimeSecrets.class);
    private final SecretsManagerClient client;
    private final JsonMapper mapper = JsonMapper.builder().build();

    RuntimeSecrets(SecretsManagerClient client) {
        this.client = client;
    }

    // Reads `field` from the JSON secret at `arn` into the app setting `property`. An optional secret is skipped when
    // its ARN is blank or it cannot be read.
    public record Secret(String property, String arn, String field, boolean optional) {
        public static Secret database(String arn) {
            return new Secret("spring.datasource.password", arn, "password", false);
        }

        public static Secret openAi(String arn) {
            return new Secret("app.ai.openai.api-key", arn, "apiKey", false);
        }

        public static Secret googleMaps(String arn) {
            return new Secret("app.explore.google.api-key", arn, "apiKey", false);
        }

        public static Secret pushKey(String arn, boolean optional) {
            return new Secret("watch.vapid.private-key", arn, "privateKey", optional);
        }
    }

    /** Fetches the given secrets from Secrets Manager (region null = the SDK's default) and returns them by setting name. */
    public static Map<String, Object> load(String region, List<Secret> secrets) {
        for (var secret : secrets) {
            if (!secret.optional()) requireArn(secret);
        }
        try (var client = newClient(region)) {
            return new RuntimeSecrets(client).fetch(secrets);
        }
    }

    private static SecretsManagerClient newClient(String region) {
        long started = System.nanoTime();
        try {
            var builder = SecretsManagerClient.builder().credentialsProvider(DefaultCredentialsProvider.builder().build());
            if (region != null) builder.region(Region.of(region));
            var client = builder.build();
            LOG.info("Runtime secrets stage=client-init status=completed elapsedMs={}", (System.nanoTime() - started) / 1_000_000);
            return client;
        } catch (RuntimeException failure) {
            LOG.warn("Runtime secrets stage=client-init status=failed elapsedMs={}", (System.nanoTime() - started) / 1_000_000);
            throw new IllegalStateException(
                    "Runtime Secrets Manager client could not be initialized; verify region and credential configuration");
        }
    }

    Map<String, Object> fetch(List<Secret> secrets) {
        var values = new HashMap<String, Object>();
        for (var secret : secrets) {
            if (secret.optional() && (secret.arn() == null || secret.arn().isBlank())) continue;
            try {
                values.put(secret.property(), field(secret));
            } catch (IllegalStateException unavailable) {
                if (!secret.optional()) throw unavailable;
                LOG.warn("Optional secret for {} could not be loaded and is skipped: {}", secret.property(), unavailable.getMessage());
            }
        }
        return Map.copyOf(values);
    }

    private String field(Secret secret) {
        String label = secret.property();
        long started = System.nanoTime();
        boolean completed = false;
        try {
            String json;
            try {
                json = client.getSecretValue(GetSecretValueRequest.builder().secretId(secret.arn()).build()).secretString();
            } catch (RuntimeException failure) {
                throw new IllegalStateException("Failed to read " + label
                        + " runtime secret; verify credentials, expiration, secret identifier and permissions");
            }
            try {
                if (json != null) {
                    var object = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(json);
                    var value = object != null && object.isObject() ? object.get(secret.field()) : null;
                    if (value != null && value.isTextual() && !value.asText().isBlank()) {
                        completed = true;
                        return value.asText();
                    }
                }
            } catch (RuntimeException failure) {
                throw new IllegalStateException(label + " runtime secret must contain valid JSON");
            }
            throw new IllegalStateException(label + " runtime secret is missing required field: " + secret.field());
        } finally {
            // Log the secret's purpose and duration, never its ARN, value or provider error body.
            LOG.info("Runtime secrets stage=secret-load secret={} status={} elapsedMs={}",
                    label, completed ? "completed" : "failed", (System.nanoTime() - started) / 1_000_000);
        }
    }

    private static void requireArn(Secret secret) {
        if (secret.arn() == null || secret.arn().isBlank())
            throw new IllegalStateException("The secret ARN for " + secret.property() + " is required for runtime secret loading");
    }
}
