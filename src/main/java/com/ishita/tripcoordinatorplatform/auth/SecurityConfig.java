package com.ishita.tripcoordinatorplatform.auth;

import jakarta.servlet.DispatcherType;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestOperations;
import org.springframework.web.client.RestTemplate;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {
    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    JwtDecoder jwtDecoder(@Value("${app.auth.issuer}") String issuer,
                          @Value("${app.auth.jwk-set-uri}") String jwks,
                          @Value("${app.auth.client-id}") String client,
                          @Value("${app.auth.api-scope}") String scope,
                          @Value("${app.auth.audience:}") String audience) {
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        return configuredDecoder(issuer, jwks, client, scope, audience,
                new RestTemplate(factory));
    }

    static NimbusJwtDecoder configuredDecoder(String issuer, String jwks, String client, String scope,
                                              String audience, RestOperations http) {
        requireHttps(issuer);
        requireHttps(jwks);
        if (!URI.create(jwks).getHost().equals(URI.create(issuer).getHost())) {
            throw new IllegalArgumentException("Authentication JWKS must belong to the configured issuer host");
        }
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).restOperations(http).build();
        decoder.setJwtValidator(validators(issuer, client, scope, audience));
        return decoder;
    }

    static void requireHttps(String value) {
        var uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Authentication endpoints require HTTPS");
        }
    }

    public static OAuth2TokenValidator<Jwt> validators(String issuer, String client, String scope, String audience) {
        if (issuer.isBlank() || client.isBlank() || scope.isBlank()) {
            throw new IllegalArgumentException("Explicit authentication issuer, client and API scope are required");
        }
        OAuth2TokenValidator<Jwt> claims = jwt -> {
            String subject = jwt.getSubject();
            Object scopes = jwt.getClaims().get("scope");
            boolean valid = "access".equals(jwt.getClaimAsString("token_use"))
                    && client.equals(jwt.getClaimAsString("client_id"))
                    && subject != null && !subject.isBlank() && subject.length() <= 255
                    && !subject.equals(client) && jwt.getExpiresAt() != null
                    && scopes instanceof String text && Arrays.asList(text.split(" ")).contains(scope)
                    && (audience.isBlank() || (jwt.getAudience() != null && jwt.getAudience().contains(audience)));
            return valid ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Invalid API access token", null));
        };
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), claims);
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) throws Exception {
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // API authentication uses bearer tokens, not browser cookies.
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable())
                .authorizeHttpRequests(a -> a
                        // Allow Spring to render errors; direct requests to /error are still denied.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness").permitAll()
                        .requestMatchers(HttpMethod.GET,
                                "/me",
                                "/trips",
                                "/trips/{id:[0-9]+}"
                        ).authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips").authenticated()
                        .requestMatchers(HttpMethod.POST, "/ai/conversations",
                                "/ai/conversations/{conversationId}/messages",
                                "/ai/conversations/{conversationId}/changes/{changeId}/confirm",
                                "/ai/conversations/{conversationId}/changes/{changeId}/skip").authenticated()
                        .requestMatchers(HttpMethod.GET, "/ai/conversations", "/ai/conversations/{conversationId}",
                                "/ai/conversations/{conversationId}/turns/{requestId}",
                                // The "which step is my answer on?" route; routes not listed here are refused for everyone.
                                "/ai/conversations/{conversationId}/turns/{requestId}/stage",
                                "/ai/conversations/{conversationId}/messages/{sequence}/places").authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips/{id:[0-9]+}/ai/conversations").authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}/messages",
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}/changes/{changeId}/confirm",
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}/changes/{changeId}/skip").authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}/turns/{requestId}",
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}/turns/{requestId}/stage",
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}/messages/{sequence}/places").authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/ai/conversations",
                                "/trips/{id:[0-9]+}/ai/conversations/{conversationId}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips/{id:[0-9]+}/reservations/discovery").authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/explore/hours").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/trips/{id:[0-9]+}/explore/hours").authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/trips/{id:[0-9]+}/explore/context",
                                "/trips/{id:[0-9]+}/explore/opportunities",
                                "/trips/{id:[0-9]+}/explore/origins",
                                "/trips/{id:[0-9]+}/explore/origin-place").authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/trips/{id:[0-9]+}/explore",
                                "/trips/{id:[0-9]+}/explore/bootstrap",
                                "/trips/{id:[0-9]+}/explore/group",
                                "/trips/{id:[0-9]+}/explore/context",
                                "/trips/{id:[0-9]+}/explore/opportunities",
                                "/trips/{id:[0-9]+}/explore/rest-plan",
                                "/trips/{id:[0-9]+}/explore/scenarios",
                                "/trips/{id:[0-9]+}/explore/window-preview",
                                "/trips/{id:[0-9]+}/explore/assistant-plan-context",
                                "/trips/{id:[0-9]+}/explore/plan/preview",
                                "/trips/{id:[0-9]+}/explore/plan/apply"
                        ).authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/members").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/trips/{id:[0-9]+}/members/{userId:[0-9]+}",
                                "/trips/{id:[0-9]+}/members/me").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/trips/{id:[0-9]+}/members/{userId:[0-9]+}/role").authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/invites", "/me/invites").authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips/{id:[0-9]+}/invites",
                                "/me/invites/{invite:[0-9]+}/accept", "/me/invites/{invite:[0-9]+}/decline").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/trips/{id:[0-9]+}/invites/{invite:[0-9]+}").authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/proposals",
                                "/trips/{id:[0-9]+}/free-together").authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips/{id:[0-9]+}/proposals",
                                "/trips/{id:[0-9]+}/proposals/{proposal:[0-9]+}/withdraw",
                                "/trips/{id:[0-9]+}/proposals/{proposal:[0-9]+}/agree",
                                "/trips/{id:[0-9]+}/proposals/{proposal:[0-9]+}/decline").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/trips/{id:[0-9]+}/proposals/{proposal:[0-9]+}/vote").authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/polls",
                                "/trips/{id:[0-9]+}/polls/{poll:[0-9]+}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips/{id:[0-9]+}/polls",
                                "/trips/{id:[0-9]+}/polls/{poll:[0-9]+}/close",
                                "/trips/{id:[0-9]+}/polls/{poll:[0-9]+}/pick",
                                "/trips/{id:[0-9]+}/polls/{poll:[0-9]+}/join").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/trips/{id:[0-9]+}/polls/{poll:[0-9]+}/vote").authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/trips/{id:[0-9]+}/itinerary",
                                "/trips/{id:[0-9]+}/itinerary/items",
                                "/trips/{id:[0-9]+}/itinerary/place-names",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}/participants",
                                "/trips/{id:[0-9]+}/members/{member:[0-9]+}/itinerary/conflicts",
                                "/trips/{id:[0-9]+}/reservations",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}/information",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}/ending-location",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}/flight-segments",
                                "/trips/{id:[0-9]+}/destinations",
                                "/trips/{id:[0-9]+}/destinations/{destination:[0-9]+}/activities"
                        ).authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/trips/{id:[0-9]+}/itinerary",
                                "/trips/{id:[0-9]+}/itinerary/items",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}/participants/{member:[0-9]+}",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}/participants/me",
                                "/trips/{id:[0-9]+}/members/{member:[0-9]+}/itinerary/conflicts/{conflict:[0-9]+}/suggestions",
                                "/trips/{id:[0-9]+}/members/{member:[0-9]+}/itinerary/conflicts/{conflict:[0-9]+}/apply",
                                "/trips/{id:[0-9]+}/reservations",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}/flight-segments",
                                "/trips/{id:[0-9]+}/destinations",
                                "/trips/{id:[0-9]+}/destinations/{destination:[0-9]+}/activities"
                        ).authenticated()
                        .requestMatchers(HttpMethod.PUT,
                                "/trips/{id:[0-9]+}",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}/note",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}/ending-location",
                                "/trips/{id:[0-9]+}/destinations/{destination:[0-9]+}",
                                "/trips/{id:[0-9]+}/destinations/{destination:[0-9]+}/activities/{activity:[0-9]+}"
                        ).authenticated()
                        .requestMatchers(HttpMethod.DELETE,
                                "/trips/{id:[0-9]+}",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}",
                                "/trips/{id:[0-9]+}/itinerary/items/{item:[0-9]+}/participants/me",
                                "/trips/{id:[0-9]+}/reservations/{reservation:[0-9]+}",
                                "/trips/{id:[0-9]+}/destinations/{destination:[0-9]+}",
                                "/trips/{id:[0-9]+}/destinations/{destination:[0-9]+}/activities/{activity:[0-9]+}"
                        ).authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/trips/{id:[0-9]+}/documents",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/extraction",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/correction-reviews",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/native-schedule-clarifications",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/booking-state",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/download-url"
                        ).authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/trips/{id:[0-9]+}/documents",
                                "/trips/{id:[0-9]+}/documents/upload-url",
                                "/trips/{id:[0-9]+}/documents/complete-upload",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/process",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/confirm",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/correction-reviews",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/native-schedule-clarifications",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/correction-reviews/{review:[0-9]+}/accept-lifecycle",
                                "/trips/{id:[0-9]+}/documents/{doc:[0-9]+}/native-schedule-clarifications/{review:[0-9]+}/accept"
                        ).authenticated()
                        .requestMatchers(HttpMethod.GET, "/me/preferences", "/trips/{id:[0-9]+}/me/preferences",
                                "/trips/{id:[0-9]+}/me/preferences/effective").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/me/preferences", "/trips/{id:[0-9]+}/me/preferences").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/trips/{id:[0-9]+}/me/preferences").authenticated()
                        .requestMatchers(HttpMethod.POST, "/trips/{id:[0-9]+}/recommendation-feedback").authenticated()
                        .requestMatchers(HttpMethod.GET, "/trips/{id:[0-9]+}/recommendation-feedback/hidden",
                                "/trips/{id:[0-9]+}/recommendation-feedback/hidden/names").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/trips/{id:[0-9]+}/recommendation-feedback/dismissals/{place}").authenticated()
                        .requestMatchers(HttpMethod.PUT,"/me").authenticated()
                        .requestMatchers(HttpMethod.POST, "/me/setup/complete", "/me/setup/interpret").authenticated()
                        // The signed-in user's own Updates inbox; the service only ever touches that user's rows.
                        .requestMatchers(HttpMethod.GET, "/me/push/public-key").authenticated()
                        .requestMatchers(HttpMethod.POST, "/me/push-subscriptions", "/me/push-subscriptions/remove").authenticated()
                        .requestMatchers(HttpMethod.GET, "/me/notifications", "/me/notifications/unread-count",
                                "/me/actions").authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/me/notifications/{id:[0-9]+}/read", "/me/notifications/read-all",
                                "/me/notifications/summary").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> {}))
                .build();
    }
}
