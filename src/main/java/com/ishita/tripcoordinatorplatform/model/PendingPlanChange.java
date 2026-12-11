package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Table(name = "pending_plan_changes")
public class PendingPlanChange {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @OnDelete(action = OnDeleteAction.CASCADE)
    @JoinColumn(name = "trip_id", nullable = false)
    private Trip trip;

    @Column(name = "item_id", nullable = false, unique = true)
    private Long itemId;

    // Null when more than one person made the edits, so all of them are told.
    @Column(name = "actor_user_id")
    private Long actorUserId;

    @Column(nullable = false)
    private boolean added;

    @Column(name = "old_title", nullable = false)
    private String oldTitle;

    @Column(name = "old_start", nullable = false)
    private LocalDateTime oldStart;

    @Column(name = "old_end")
    private LocalDateTime oldEnd;

    @Column(name = "old_time_zone", length = 100)
    private String oldTimeZone;

    @Column(name = "old_activity_id")
    private Long oldActivityId;

    @Column(name = "send_at", nullable = false)
    private Instant sendAt;

    public PendingPlanChange() {
    }

    public PendingPlanChange(ItineraryItem item, Long actorUserId, boolean added) {
        this.trip = item.getItinerary().getTrip();
        this.itemId = item.getId();
        this.actorUserId = actorUserId;
        this.added = added;
        this.oldTitle = item.getTitle();
        this.oldStart = item.getStartDateTime();
        this.oldEnd = item.getEndDateTime();
        this.oldTimeZone = item.getTimeZone();
        this.oldActivityId = item.getActivity() == null ? null : item.getActivity().getId();
    }

    public boolean timeChanged(ItineraryItem item) {
        return !oldStart.equals(item.getStartDateTime()) || !Objects.equals(oldEnd, item.getEndDateTime());
    }

    // The edit form fills in a zone for a plan that has none, which doesn't move it.
    public boolean timeZoneChanged(ItineraryItem item) {
        return oldTimeZone != null && !oldTimeZone.equals(item.getTimeZone());
    }

    public boolean placeChanged(ItineraryItem item) {
        Long activityId = item.getActivity() == null ? null : item.getActivity().getId();
        return !Objects.equals(oldActivityId, activityId);
    }

    public Long getId() {
        return id;
    }

    public Trip getTrip() {
        return trip;
    }

    public Long getItemId() {
        return itemId;
    }

    public Long getActorUserId() {
        return actorUserId;
    }

    public void setActorUserId(Long actorUserId) {
        this.actorUserId = actorUserId;
    }

    public boolean isAdded() {
        return added;
    }

    public String getOldTitle() {
        return oldTitle;
    }

    public LocalDateTime getOldStart() {
        return oldStart;
    }

    public LocalDateTime getOldEnd() {
        return oldEnd;
    }

    public String getOldTimeZone() {
        return oldTimeZone;
    }

    public Instant getSendAt() {
        return sendAt;
    }

    public void setSendAt(Instant sendAt) {
        this.sendAt = sendAt;
    }
}
