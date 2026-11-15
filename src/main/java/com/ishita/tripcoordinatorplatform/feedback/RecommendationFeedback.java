package com.ishita.tripcoordinatorplatform.feedback;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * What one traveller did with one recommended place on one trip: added it or dismissed it.
 * Only the Google place ID is kept, never other Google content. Saving the same action again updates this row.
 */
@Entity
@Table(name = "recommendation_feedback")
public class RecommendationFeedback {
    /** What the traveller did. */
    public enum Action { ADDED, DISMISSED }

    /** Why a place was dismissed. ALREADY_BEEN also hides the place on the traveller's other trips. */
    public enum Reason { NOT_INTERESTED, TOO_FAR, TOO_EXPENSIVE, ALREADY_BEEN }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "trip_id", nullable = false, updatable = false)
    private Long tripId;

    @Column(name = "place_id", nullable = false, updatable = false)
    private String placeId;

    private String interest;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Action action;

    @Enumerated(EnumType.STRING)
    private Reason reason;

    @Column(nullable = false)
    private Instant createdAt;

    protected RecommendationFeedback() {}

    public RecommendationFeedback(Long userId, Long tripId, String placeId, Action action) {
        this.userId = userId;
        this.tripId = tripId;
        this.placeId = placeId;
        this.action = action;
    }

    public String getPlaceId() { return placeId; }
    public String getInterest() { return interest; }
    public Action getAction() { return action; }
    public Reason getReason() { return reason; }
    public Instant getCreatedAt() { return createdAt; }

    /** Records the latest interest and reason for this action, and when it happened. */
    public void update(String interest, Reason reason) {
        this.interest = interest;
        this.reason = reason;
        this.createdAt = Instant.now();
    }
}
