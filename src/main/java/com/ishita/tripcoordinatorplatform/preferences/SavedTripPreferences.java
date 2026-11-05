package com.ishita.tripcoordinatorplatform.preferences;

import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** What one traveller wants differently on one trip. At most one row per trip and person. */
@Entity
@Table(name = "trip_member_preferences")
public class SavedTripPreferences {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "trip_id", nullable = false, updatable = false)
    private Long tripId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private TravellerPreferences preferences;

    @Column(nullable = false)
    private Instant updatedAt;

    protected SavedTripPreferences() {}

    public SavedTripPreferences(Long tripId, Long userId, TravellerPreferences preferences) {
        this.tripId = tripId;
        this.userId = userId;
        replace(preferences);
    }

    public TravellerPreferences getPreferences() { return preferences; }

    /** Swaps in the new choices and notes when. */
    public void replace(TravellerPreferences preferences) {
        this.preferences = preferences;
        this.updatedAt = Instant.now();
    }
}
