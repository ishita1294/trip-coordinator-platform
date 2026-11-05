package com.ishita.tripcoordinatorplatform.preferences;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

/** Finds the trip-specific preferences of one traveller. */
public interface SavedTripPreferencesRepository extends JpaRepository<SavedTripPreferences, Long> {
    Optional<SavedTripPreferences> findByTripIdAndUserId(Long tripId, Long userId);
}
