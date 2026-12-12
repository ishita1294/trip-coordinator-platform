package com.ishita.tripcoordinatorplatform.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

@Profile("!document-worker")
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.updates.execution-mode", havingValue = "AWS")
public class UpdatesPublisherConfig {

    // Not a default candidate, so document processing still gets its own client.
    @Bean(destroyMethod = "close", defaultCandidate = false)
    public SqsClient updatesSqsClient(
            @Value("${app.updates.sqs.region:us-east-1}") String region,
            @Value("${app.updates.sqs.queue-url}") String queueUrl
    ) {
        if (queueUrl.isBlank()) {
            throw new IllegalStateException("app.updates.sqs.queue-url is required when app.updates.execution-mode is AWS");
        }
        return SqsClient.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build();
    }
}
