package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.Instant;

@Entity
@Table(name = "trip_polls")
public class TripPoll {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "trip_id", nullable = false)
    private Trip trip;

    @ManyToOne
    @JoinColumn(name = "created_by", nullable = false)
    private TripMember createdBy;

    // Lazy: a destination loaded while its trip is being deleted turns the usual conflict into a server error.
    @ManyToOne(fetch = FetchType.LAZY)
    @OnDelete(action = OnDeleteAction.CASCADE)
    @JoinColumn(name = "destination_id", nullable = false)
    private Destination destination;

    @Column(name = "time_zone", nullable = false, length = 100)
    private String timeZone;

    // A tied poll that is still waiting for a pick at this time gets closed.
    @Column(name = "window_starts_at", nullable = false)
    private Instant windowStartsAt;

    @Column(name = "decide_by", nullable = false)
    private Instant decideBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TripPollStatus status = TripPollStatus.OPEN;

    @Column(name = "not_added_reason")
    private String notAddedReason;

    @Column(length = 500)
    private String note;

    @ManyToOne
    @OnDelete(action = OnDeleteAction.SET_NULL)
    @JoinColumn(name = "itinerary_item_id")
    private ItineraryItem itineraryItem;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    public TripPoll() {
    }

    public Long getId() {
        return id;
    }

    public Trip getTrip() {
        return trip;
    }

    public void setTrip(Trip trip) {
        this.trip = trip;
    }

    public TripMember getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(TripMember createdBy) {
        this.createdBy = createdBy;
    }

    public Destination getDestination() {
        return destination;
    }

    public void setDestination(Destination destination) {
        this.destination = destination;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    public Instant getWindowStartsAt() {
        return windowStartsAt;
    }

    public void setWindowStartsAt(Instant windowStartsAt) {
        this.windowStartsAt = windowStartsAt;
    }

    public Instant getDecideBy() {
        return decideBy;
    }

    public void setDecideBy(Instant decideBy) {
        this.decideBy = decideBy;
    }

    public TripPollStatus getStatus() {
        return status;
    }

    public void setStatus(TripPollStatus status) {
        this.status = status;
    }

    public String getNotAddedReason() {
        return notAddedReason;
    }

    public void setNotAddedReason(String notAddedReason) {
        this.notAddedReason = notAddedReason;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public ItineraryItem getItineraryItem() {
        return itineraryItem;
    }

    public void setItineraryItem(ItineraryItem itineraryItem) {
        this.itineraryItem = itineraryItem;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getClosedAt() {
        return closedAt;
    }

    public void setClosedAt(Instant closedAt) {
        this.closedAt = closedAt;
    }
}
