package com.ishita.tripcoordinatorplatform.preferences;

import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A person's own saved preferences, one row per user. */
@Entity
@Table(name = "traveller_preferences")
public class SavedTravellerPreferences {
    @Id
    @Column(name = "user_id")
    private Long userId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private TravellerPreferences preferences;

    @Column(nullable = false)
    private Instant updatedAt;

    protected SavedTravellerPreferences() {}

    public SavedTravellerPreferences(Long userId, TravellerPreferences preferences) {
        this.userId = userId;
        replace(preferences);
    }

    public TravellerPreferences getPreferences() { return preferences; }

    /** Swaps in the new preferences and notes when. */
    public void replace(TravellerPreferences preferences) {
        this.preferences = preferences;
        this.updatedAt = Instant.now();
    }
}
