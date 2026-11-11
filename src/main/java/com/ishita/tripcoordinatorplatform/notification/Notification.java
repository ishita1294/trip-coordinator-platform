package com.ishita.tripcoordinatorplatform.notification;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One message in a person's Updates inbox, about one trip.
 * It is read from the database for the inbox; new rows are created through NotificationService.
 */
@Entity
@Table(name = "notifications")
public class Notification {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "trip_id", nullable = false, updatable = false)
    private Long tripId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private NotificationKind kind;

    @Column(nullable = false)
    private String type;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String body;

    @Column(nullable = false)
    private String link;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "deliver_after", nullable = false)
    private Instant deliverAfter;

    @Column(name = "read_at")
    private Instant readAt;

    @Column(name = "done_at")
    private Instant doneAt;

    @Column(name = "dedupe_key", nullable = false, updatable = false)
    private String dedupeKey;

    protected Notification() {
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Long getTripId() { return tripId; }
    public NotificationKind getKind() { return kind; }
    public String getType() { return type; }
    public String getTitle() { return title; }
    public String getBody() { return body; }
    public String getLink() { return link; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getDeliverAfter() { return deliverAfter; }
    public Instant getReadAt() { return readAt; }
    public Instant getDoneAt() { return doneAt; }
    public String getDedupeKey() { return dedupeKey; }
}
