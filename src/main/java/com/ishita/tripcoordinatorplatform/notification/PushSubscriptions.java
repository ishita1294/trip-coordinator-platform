package com.ishita.tripcoordinatorplatform.notification;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PushSubscriptions {
    private static final int MAX_PER_PERSON = 10;

    private final PushSubscriptionRepository subscriptions;

    public PushSubscriptions(PushSubscriptionRepository subscriptions) {
        this.subscriptions = subscriptions;
    }

    @Transactional
    public void subscribe(Long userId, String endpoint, String p256dh, String auth) {
        if (!isAllowedEndpoint(endpoint) || !hasValidKeys(p256dh, auth))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This browser's push address is not accepted");
        var existing = subscriptions.findByEndpoint(endpoint);
        if (existing.isPresent()) {
            existing.get().reassign(userId, p256dh, auth);
            return;
        }
        if (subscriptions.countByUserId(userId) >= MAX_PER_PERSON)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Too many browsers are already turned on");
        subscriptions.save(new PushSubscription(userId, endpoint, p256dh, auth, Instant.now()));
    }

    @Transactional
    public boolean unsubscribe(Long userId, String endpoint) {
        return endpoint != null && subscriptions.deleteForUser(userId, endpoint) > 0;
    }

    private static boolean hasValidKeys(String p256dh, String auth) {
        return !isBlank(p256dh) && !isBlank(auth) && p256dh.length() <= 200 && auth.length() <= 100;
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static final List<String> ALLOWED_HOSTS = List.of(
            "fcm.googleapis.com",
            "updates.push.services.mozilla.com",
            "web.push.apple.com");

    private static final List<String> ALLOWED_ENDINGS = List.of(
            ".push.services.mozilla.com",
            ".push.apple.com",
            ".notify.windows.com");

    // The server posts to this address itself, so anything but a known push service could reach our own network.
    public static boolean isAllowedEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank() || endpoint.length() > 2000) return false;
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException notAnAddress) {
            return false;
        }
        String host = uri.getHost();
        boolean isPlainHttpsAddress = "https".equals(uri.getScheme()) && host != null
                && uri.getUserInfo() == null && uri.getFragment() == null;
        boolean isDefaultPort = uri.getPort() == -1 || uri.getPort() == 443;
        if (!isPlainHttpsAddress || !isDefaultPort) return false;
        String lower = host.toLowerCase();
        return ALLOWED_HOSTS.contains(lower) || ALLOWED_ENDINGS.stream().anyMatch(lower::endsWith);
    }
}
