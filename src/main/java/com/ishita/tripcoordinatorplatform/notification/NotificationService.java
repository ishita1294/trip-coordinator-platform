package com.ishita.tripcoordinatorplatform.notification;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Creates and manages the messages in people's Updates inbox.
 * Creating is "only if not already there", reading is always limited to the person's own messages,
 * and ordinary messages created during quiet hours (22:00-07:00 trip time) are held until 07:00.
 */
@Service
public class NotificationService {
    static final int PAGE_SIZE = 30;
    private static final Instant FAR_FUTURE = Instant.parse("9999-12-31T00:00:00Z");

    private final NotificationRepository notifications;
    private final TripTimeZone tripTimeZone;
    private final Clock clock;

    /** The clock is optional: the real app uses the system clock, and tests may supply one that tells a chosen time. */
    @Autowired
    public NotificationService(NotificationRepository notifications, TripTimeZone tripTimeZone, ObjectProvider<Clock> clock) {
        this.notifications = notifications;
        this.tripTimeZone = tripTimeZone;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * Adds the message unless this user already has one with the same dedupe key.
     * Safe to call twice, or from two copies of the app at once. Returns true only when a new message was added.
     */
    @Transactional
    public boolean createIfNotThere(NewNotification message) {
        Instant created = now();
        var zone = message.urgent() ? null : tripTimeZone.at(message.tripId(), created).orElse(null);
        Instant showFrom = QuietHours.showFrom(created, zone, message.urgent());
        int added = notifications.insertIfNotThere(message.userId(), message.tripId(), message.kind().name(), message.type(),
                message.title(), message.body() == null ? "" : message.body(), message.link(), created,
                showFrom.truncatedTo(ChronoUnit.MICROS), message.dedupeKey());
        return added == 1;
    }

    /** One page of the person's visible messages, newest first. {@code before} is the cursor from the previous page. */
    @Transactional
    public NotificationPage inbox(Long userId, NotificationTab tab, boolean unreadOnly, String before) {
        closeFinishedActions(userId);
        Cursor start = Cursor.parse(before);
        List<Notification> rows = notifications.page(userId, now(), tab.kinds(), unreadOnly, start.time(), start.id(),
                PageRequest.ofSize(PAGE_SIZE + 1));
        boolean more = rows.size() > PAGE_SIZE;
        List<Notification> shown = more ? rows.subList(0, PAGE_SIZE) : rows;
        String next = more ? Cursor.of(shown.get(shown.size() - 1)) : null;
        return new NotificationPage(shown.stream().map(NotificationResponse::from).toList(), next);
    }

    /** How many visible messages the person has not read yet. */
    @Transactional
    public long unreadCount(Long userId) {
        closeFinishedActions(userId);
        return notifications.countByUserIdAndDeliverAfterLessThanEqualAndReadAtIsNull(userId, now());
    }

    /** Marks one of the person's own messages as read. Returns false if there is no such message for them. */
    @Transactional
    public boolean markRead(Long userId, Long notificationId) {
        Instant now = now();
        if (!notifications.existsByIdAndUserIdAndDeliverAfterLessThanEqual(notificationId, userId, now)) return false;
        notifications.markRead(notificationId, userId, now);
        return true;
    }

    /** Marks all the person's visible messages as read, optionally only those on one tab. Returns how many changed. */
    @Transactional
    public int markAllRead(Long userId, NotificationTab tab) {
        return notifications.markAllRead(userId, tab.kinds(), now());
    }

    /** Marks the person's message with this dedupe key as done (and read). Returns how many changed. */
    @Transactional
    public int markDone(Long userId, String dedupeKey) {
        return notifications.markDone(userId, dedupeKey, now());
    }

    /** Ticks off "document is ready to review" actions whose document was confirmed or deleted since. */
    private void closeFinishedActions(Long userId) {
        notifications.closeFinishedDocumentActions(userId, now());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** A position in the inbox, written as "shownAt|id", so the next page starts just after it. */
    private record Cursor(Instant time, Long id) {
        static Cursor parse(String text) {
            if (text == null || text.isBlank()) return new Cursor(FAR_FUTURE, Long.MAX_VALUE);
            try {
                String[] parts = text.split("\\|");
                return new Cursor(Instant.parse(parts[0]), Long.parseLong(parts[1]));
            } catch (RuntimeException badCursor) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
            }
        }

        static String of(Notification last) {
            return last.getDeliverAfter() + "|" + last.getId();
        }
    }
}
