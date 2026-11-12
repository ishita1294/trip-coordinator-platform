package com.ishita.tripcoordinatorplatform.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The master switch for the scheduled "watch" work (the 5-minute sweep and everything built on it).
 * It is off unless {@code watch.enabled=true} is set. The inbox and the "document is ready" notice work either way.
 */
@Component
public class WatchSettings {
    private final boolean enabled;

    public WatchSettings(@Value("${watch.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    /** True when the scheduled watch work should run. */
    public boolean enabled() {
        return enabled;
    }
}
