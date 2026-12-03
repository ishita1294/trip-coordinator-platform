package com.ishita.tripcoordinatorplatform.notification;

import java.security.Security;
import java.util.concurrent.TimeUnit;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.PushService;
import nl.martijndwars.webpush.Urgency;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.stereotype.Component;

@Component
public class WebPushTransport {
    // A reminder is useless after 90 minutes.
    private static final int KEEP_SECONDS = 90 * 60;
    // A slow push service would otherwise hold up the sweep.
    private static final int WAIT_SECONDS = 10;

    private final VapidKeys keys;
    private PushService service;

    public WebPushTransport(VapidKeys keys) {
        this.keys = keys;
    }

    public int send(PushSubscription subscription, String payloadJson, boolean urgent) throws Exception {
        var notification = Notification.builder()
                .endpoint(subscription.getEndpoint())
                .userPublicKey(subscription.getP256dh())
                .userAuth(subscription.getAuth())
                .payload(payloadJson)
                .ttl(KEEP_SECONDS)
                .urgency(urgent ? Urgency.HIGH : Urgency.NORMAL)
                .build();
        var response = pushService().sendAsync(notification).get(WAIT_SECONDS, TimeUnit.SECONDS);
        return response.getStatusLine().getStatusCode();
    }

    private synchronized PushService pushService() throws Exception {
        if (service == null) {
            if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                Security.addProvider(new BouncyCastleProvider());
            }
            service = new PushService(keys.publicKey(), keys.privateKey(), keys.subject());
        }
        return service;
    }
}
