package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Updates inbox for the signed-in person. Every call works only on the caller's own messages;
 * a message that belongs to someone else looks exactly like one that does not exist.
 */
@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/me/notifications")
public class NotificationController {
    private final CurrentUser current;
    private final NotificationService notifications;
    private final InboxSummaryService summaries;

    public NotificationController(CurrentUser current, NotificationService notifications, InboxSummaryService summaries) {
        this.current = current;
        this.notifications = notifications;
        this.summaries = summaries;
    }

    /** The inbox, newest first, one page at a time. Optional filters: tab, unread=true, and the "before" cursor. */
    @GetMapping
    public NotificationPage inbox(@RequestParam(required = false) String tab,
                                  @RequestParam(defaultValue = "false") boolean unread,
                                  @RequestParam(required = false) String before) {
        return notifications.inbox(current.require().getId(), NotificationTab.fromText(tab), unread, before);
    }

    /** The number shown on the Updates badge. */
    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount() {
        return Map.of("count", notifications.unreadCount(current.require().getId()));
    }

    @PostMapping("/summary")
    public CatchUp summary() {
        return new CatchUp(summaries.catchUp(current.require().getId()));
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<Void> markRead(@PathVariable Long id) {
        if (!notifications.markRead(current.require().getId(), id))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification not found");
        return ResponseEntity.noContent().build();
    }

    /** Marks every visible message as read, or only those on one tab. */
    @PostMapping("/read-all")
    public Map<String, Integer> markAllRead(@RequestParam(required = false) String tab) {
        return Map.of("marked", notifications.markAllRead(current.require().getId(), NotificationTab.fromText(tab)));
    }
}
