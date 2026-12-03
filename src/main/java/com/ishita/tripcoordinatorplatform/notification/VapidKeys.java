package com.ishita.tripcoordinatorplatform.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// Push stays off while any of the three values is missing.
@Component
public record VapidKeys(@Value("${watch.vapid.public-key:}") String publicKey,
                        @Value("${watch.vapid.private-key:}") String privateKey,
                        @Value("${watch.vapid.subject:}") String subject) {

    public boolean isComplete() {
        return !publicKey.isBlank() && !privateKey.isBlank() && !subject.isBlank();
    }
}
