package com.ishita.tripcoordinatorplatform.intelligence.google;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClientResponseException;

@Component
class GoogleMapsClient {
    private final RestClient client;
    private final String apiKey;
    private final boolean enabled;
    private final GoogleRequestBudget budget;
    private record RequestKey(String url, String mask, Object body) {}
    Instant departureAt(Instant requested) {return budget.departureAt(requested);}
    private RequestKey key(String url,String mask,Object body) {
        // Masks are sets. Body maps have structural equality; preserve all time/mode/location distinctions.
        return new RequestKey(url,String.join(",",new TreeSet<>(Arrays.asList(mask.split(",")))),body);
    }

    @Autowired
    GoogleMapsClient(@Value("${app.explore.google.api-key:}") String apiKey,
                     @Value("${app.explore.google.enabled:false}") boolean enabled, GoogleRequestBudget budget) {
        this.budget = budget;
        this.apiKey = apiKey;
        this.enabled = enabled;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        client = RestClient.builder().requestFactory(factory).build();
    }

    GoogleMapsClient(String apiKey,boolean enabled,GoogleRequestBudget budget,RestClient client) {
        this.apiKey=apiKey;this.enabled=enabled;this.budget=budget;this.client=client;
    }

    JsonNode get(String url, String mask) {
        requireConfigured();
        return budget.call("places.details", key(url,mask,null), () -> { try {
            var result = client.get().uri(url).header("X-Goog-Api-Key", apiKey)
                    .header("X-Goog-FieldMask", mask).retrieve().body(JsonNode.class);
            if (result == null) throw new ProviderUnavailableException("Google Maps returned an empty response");
            return result;
        } catch (RestClientResponseException exception) {
            throw failure(exception);
        } catch (RuntimeException exception) {
            throw new ProviderUnavailableException("Google place details lookup failed; check access, quota and connectivity");
        } });
    }
    private ProviderUnavailableException failure(RestClientResponseException failure) {
        if(failure.getStatusCode()
                .value()!=429) return new ProviderUnavailableException("Google provider request failed (HTTP "+failure.getStatusCode()
                .value()+"); no automatic retry was performed.");
        Duration delay=Duration.ofSeconds(60);
        String header=failure.getResponseHeaders()==null ? null:failure.getResponseHeaders().getFirst("Retry-After");
        if(header!=null) try {
            delay=header.matches("[0-9]+") ? Duration.ofSeconds(Long.parseLong(header))
                : Duration.between(Instant.now(),ZonedDateTime.parse(header,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch(RuntimeException ignored) { /* Use sanitized conservative backoff, never provider bodies. */ }
        delay=Duration.ofSeconds(Math.max(1,Math.min(300,delay.toSeconds())));
        return new ProviderUnavailableException("Google provider quota exhausted (HTTP 429). Retry no earlier than "+Instant.now()
                .plus(delay)+"; no automatic retry was performed. Previous route/hour evidence was not refreshed.","GOOGLE_QUOTA_EXHAUSTED",
                Instant.now().plus(delay));
    }
    private void requireConfigured() {
        if (!enabled || apiKey == null
                || apiKey.isBlank()) throw new ProviderUnavailableException("Google Maps is not configured for EXPLORE");
    }
    record RouteReply(JsonNode response, Instant departureAt) {}
    JsonNode post(String url,String mask,Object body) {return postReply(url,mask,body).response();}
    RouteReply postRoute(String url,String mask,Object body) {return postReply(url,mask,body);}
    private RouteReply postReply(String url, String mask, Object body) {
        requireConfigured();
        String operation = url.contains("computeRoutes") ? "routes.compute" : url.contains("searchNearby") ? "places.nearby"
                : "places.text";
        return budget.call(operation, key(url,mask,body), () -> { try {
            Object dispatchedBody=body;
            Instant sentDeparture=null;
            if(operation.equals("routes.compute") && body instanceof Map<?,?> fields
                    && fields.get("departureTime") instanceof String time) {
                sentDeparture=Instant.parse(time);
                var earliest=Instant.now().plusSeconds(2);
                if(sentDeparture.isBefore(earliest)) {
                    var corrected=new HashMap<Object,Object>(fields);sentDeparture=earliest;
                    corrected.put("departureTime",sentDeparture.toString());dispatchedBody=corrected;
                }
            }
            var result = client.post().uri(url).header("X-Goog-Api-Key", apiKey)
                    .header("X-Goog-FieldMask", mask).contentType(MediaType.APPLICATION_JSON)
                    .body(dispatchedBody).retrieve().body(JsonNode.class);
            if (result == null) throw new ProviderUnavailableException("Google Maps returned an empty response");
            return new RouteReply(result,sentDeparture);
        } catch (ProviderUnavailableException exception) {
            throw exception;
        } catch (RestClientResponseException exception) {
            throw failure(exception);
        } catch (RuntimeException exception) {
            throw new ProviderUnavailableException("Google Maps lookup failed; check provider access, quota and connectivity");
        } });
    }
}
