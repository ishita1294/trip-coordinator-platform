package com.ishita.tripcoordinatorplatform.notification;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

/** The messages in people's Updates inbox. Ordinary messages created during quiet hours are held until 07:00. */
@Service
public class NotificationService {
    static final int PAGE_SIZE = 30;
    private static final Set<String> PUSH_WORTHY_TYPES = Set.of("BOOKING_COMING_UP", "FLIGHT_TOMORROW", "FLIGHT_TODAY", "HOTEL_CHECK_IN",
            "HOTEL_CHECK_OUT", "TRIP_STARTS_TOMORROW", "DOCUMENT_READY", "DOCUMENT_READING_FAILED");
    private static final Instant FAR_FUTURE = Instant.parse("9999-12-31T00:00:00Z");

    private final NotificationRepository notifications;
    private final TripTimeZone tripTimeZone;
    private final Clock clock;
    private final WebPushSender push;

    public NotificationService(NotificationRepository notifications, TripTimeZone tripTimeZone, ObjectProvider<Clock> clock,
                               WebPushSender push) {
        this.notifications = notifications;
        this.tripTimeZone = tripTimeZone;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.push = push;
    }

    // Returns true only if the message was added; a new push-worthy one that is visible now is pushed after the commit.
    @Transactional
    public boolean createIfNotThere(NewNotification message) {
        Instant created = now();
        String body = message.body() == null ? "" : message.body();
        var zone = message.skipQuietHours() ? null : tripTimeZone.at(message.tripId(), created).orElse(null);
        Instant showFrom = QuietHours.showFrom(created, zone, message.skipQuietHours());
        int added = notifications.insertIfNotThere(message.userId(), message.tripId(), message.kind().name(), message.type(),
                message.title(), body, message.link(), created,
                showFrom.truncatedTo(ChronoUnit.MICROS), message.dedupeKey());
        if (added == 1 && PUSH_WORTHY_TYPES.contains(message.type()) && !showFrom.isAfter(created))
            sendPushAfterSave(message, body);
        return added == 1;
    }

    private void sendPushAfterSave(NewNotification message, String body) {
        Runnable send = () -> push.send(message.userId(), new WebPushSender.Message(message.title(), body,
                message.link(), message.dedupeKey(), message.urgent()));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    /** {@code before} is the cursor returned with the previous page. */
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

    /** Marks the person's visible messages (on one tab, or all) as read; returns how many changed. */
    @Transactional
    public int markAllRead(Long userId, NotificationTab tab) {
        return notifications.markAllRead(userId, tab.kinds(), now());
    }

    @Transactional
    public int markDone(Long userId, String dedupeKey) {
        return notifications.markDone(userId, dedupeKey, now());
    }

    private void closeFinishedActions(Long userId) {
        Instant now = now();
        notifications.closeFinishedDocumentActions(userId, now);
        notifications.closeFinishedInviteActions(userId, now);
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
