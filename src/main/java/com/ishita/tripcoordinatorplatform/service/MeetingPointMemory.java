package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Remembers the meeting place a traveller confirmed for a booking, so Explore does not ask again after a restart or page reload.
 * Following Google's terms, only the Google place ID is saved (plus the fact that the traveller confirmed it): never Google's
 * coordinates, name or address. Values that came from the booking document are never touched.
 */
@Service
public class MeetingPointMemory {
    private final ItineraryItemRepository items;

    public MeetingPointMemory(ItineraryItemRepository items) {
        this.items = items;
    }

    /**
     * Saves the confirmed Google place ID on the booking behind this itinerary item (the item must belong to the trip). Returns true
     * when it was saved, and false when the item is not a booking, the ID is missing, or the booking's document already gave exact
     * coordinates for its meeting point.
     */
    @Transactional
    public boolean remember(Long tripId, Long itemId, String googlePlaceId) {
        if (googlePlaceId == null || googlePlaceId.isBlank()) return false;
        var item = items.findByIdAndItinerary_Trip_Id(itemId, tripId).orElse(null);
        var booking = item == null ? null : item.getReservation();
        if (booking == null) return false;
        var current = booking.getStructuredLocation();
        if (current != null && current.getLatitude() != null && current.getLongitude() != null) return false;
        booking.confirmMeetingPlace(googlePlaceId);
        return true;
    }
}
