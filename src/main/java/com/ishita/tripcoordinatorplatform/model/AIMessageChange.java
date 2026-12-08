package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDateTime;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** A change Ask AI suggested with an answer. It only happens if the traveller confirms it. Place IDs only, never names. */
@Entity
@Table(name = "ai_message_changes")
public class AIMessageChange {
    public enum Kind { MOVE, REMOVE, ADD_PLACE }

    public enum Status { PENDING, DONE, SKIPPED }

    /** A checked suggestion, not saved yet. */
    public record Draft(Long tripId, Kind kind, Long itemId, String placeId, Long destinationId, LocalDateTime startAt, LocalDateTime endAt,
            String timeZone) {}

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "message_id", nullable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private AIMessage message;

    @Column(name = "change_position", nullable = false, updatable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Kind kind;

    @Column(nullable = false, updatable = false)
    private Long tripId;

    private Long itemId;
    private String placeId;
    private Long destinationId;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private String timeZone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.PENDING;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    private Instant decidedAt;

    protected AIMessageChange() {}

    public AIMessageChange(AIMessage message, int position, Draft draft) {
        this.message = message;
        this.position = position;
        tripId = draft.tripId();
        kind = draft.kind();
        itemId = draft.itemId();
        placeId = draft.placeId();
        destinationId = draft.destinationId();
        startAt = draft.startAt();
        endAt = draft.endAt();
        timeZone = draft.timeZone();
    }

    public void decide(Status status) {
        this.status = status;
        decidedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getMessageId() { return message.getId(); }
    public Long getTripId() { return tripId; }
    public Kind getKind() { return kind; }
    public Long getItemId() { return itemId; }
    public String getPlaceId() { return placeId; }
    public Long getDestinationId() { return destinationId; }
    public LocalDateTime getStartAt() { return startAt; }
    public LocalDateTime getEndAt() { return endAt; }
    public String getTimeZone() { return timeZone; }
    public Status getStatus() { return status; }
}
