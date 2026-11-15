package com.ishita.tripcoordinatorplatform.preferences;

import org.springframework.data.jpa.repository.JpaRepository;

/** Finds a person's own saved preferences by their user id. */
public interface SavedTravellerPreferencesRepository extends JpaRepository<SavedTravellerPreferences, Long> {}
