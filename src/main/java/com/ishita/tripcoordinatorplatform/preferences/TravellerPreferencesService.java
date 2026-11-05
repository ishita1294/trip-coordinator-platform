package com.ishita.tripcoordinatorplatform.preferences;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saves and reads traveller preferences. Every method takes the signed-in person's id, so nobody can reach
 * another person's preferences. Whether the person belongs to the trip is checked by the caller (the controller).
 */
@Service
public class TravellerPreferencesService {
    private final SavedTravellerPreferencesRepository personal;
    private final SavedTripPreferencesRepository perTrip;

    public TravellerPreferencesService(SavedTravellerPreferencesRepository personal, SavedTripPreferencesRepository perTrip) {
        this.personal = personal;
        this.perTrip = perTrip;
    }

    /** The person's own preferences; empty if they have not saved any. */
    @Transactional(readOnly = true)
    public TravellerPreferences mine(Long userId) {
        return personal.findById(userId).map(SavedTravellerPreferences::getPreferences).orElse(TravellerPreferences.empty());
    }

    /** Replaces the person's own preferences with the checked ones. */
    @Transactional
    public TravellerPreferences saveMine(Long userId, TravellerPreferences sent) {
        TravellerPreferences checked = PreferenceChecks.check(sent, false);
        var saved = personal.findById(userId).orElseGet(() -> new SavedTravellerPreferences(userId, checked));
        saved.replace(checked);
        personal.save(saved);
        return checked;
    }

    /** The person's changes for one trip; empty if they have none. */
    @Transactional(readOnly = true)
    public TravellerPreferences tripOverride(Long tripId, Long userId) {
        return perTrip.findByTripIdAndUserId(tripId, userId).map(SavedTripPreferences::getPreferences)
                .orElse(TravellerPreferences.empty());
    }

    /** Replaces the person's changes for one trip with the checked ones. */
    @Transactional
    public TravellerPreferences saveTripOverride(Long tripId, Long userId, TravellerPreferences sent) {
        TravellerPreferences checked = PreferenceChecks.check(sent, true);
        var saved = perTrip.findByTripIdAndUserId(tripId, userId).orElseGet(() -> new SavedTripPreferences(tripId, userId, checked));
        saved.replace(checked);
        perTrip.save(saved);
        return checked;
    }

    /** Removes the person's changes for one trip, so their own preferences apply again. Nothing happens if there are none. */
    @Transactional
    public void deleteTripOverride(Long tripId, Long userId) {
        perTrip.findByTripIdAndUserId(tripId, userId).ifPresent(perTrip::delete);
    }

    /** What applies on this trip: the person's own preferences with their trip changes on top, field by field. */
    @Transactional(readOnly = true)
    public TravellerPreferences effective(Long tripId, Long userId) {
        return mine(userId).withOverride(tripOverride(tripId, userId));
    }
}
