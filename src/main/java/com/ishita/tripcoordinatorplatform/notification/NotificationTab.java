package com.ishita.tripcoordinatorplatform.notification;

import java.util.EnumSet;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The three tabs of the Updates inbox. Each tab shows some of the message kinds:
 * "all" shows everything, "mentions" only mentions and "actions" only things to do.
 */
public enum NotificationTab {
    ALL(EnumSet.allOf(NotificationKind.class)),
    MENTIONS(EnumSet.of(NotificationKind.MENTION)),
    ACTIONS(EnumSet.of(NotificationKind.ACTION));

    private final Set<NotificationKind> kinds;

    NotificationTab(Set<NotificationKind> kinds) {
        this.kinds = kinds;
    }

    /** The message kinds this tab shows. */
    public Set<NotificationKind> kinds() {
        return kinds;
    }

    /** Turns the text from the web address ("all", "mentions", "actions") into a tab; empty means "all". */
    public static NotificationTab fromText(String text) {
        if (text == null || text.isBlank()) return ALL;
        for (NotificationTab tab : values()) {
            if (tab.name().equalsIgnoreCase(text.trim())) return tab;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown tab. Use all, mentions or actions.");
    }
}
