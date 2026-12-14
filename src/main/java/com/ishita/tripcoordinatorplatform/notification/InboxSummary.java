package com.ishita.tripcoordinatorplatform.notification;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "inbox_summaries")
public class InboxSummary {
    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "last_opened_at", nullable = false)
    private Instant lastOpenedAt;

    private String summary;

    @Column(name = "covers_up_to")
    private Instant coversUpTo;

    protected InboxSummary() {
    }

    public Instant getLastOpenedAt() {
        return lastOpenedAt;
    }

    public String getSummary() {
        return summary;
    }

    public Instant getCoversUpTo() {
        return coversUpTo;
    }
}
