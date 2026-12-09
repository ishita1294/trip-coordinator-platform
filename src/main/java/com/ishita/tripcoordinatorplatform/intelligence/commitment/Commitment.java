package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import java.time.Instant;
import java.time.LocalDateTime;

/** meetingPlaceName and meetingPlaceCity are for showing on screen only; never stored. */
public record Commitment(Long itineraryItemId, String title, Instant startsAt, Instant requiredArrivalAt,
        Coordinates destination, String timeZone, String timezoneSource, String arrivalPolicy,
        int arrivalLeadMinutes, String destinationSource, LocalDateTime scheduledLocalStart, String meetingPlaceName,
        String meetingPlaceCity) {
    /** A plan typed by hand has no location, so there is nothing to travel to. */
    public boolean hasLocation() {
        return destination != null;
    }

    public Commitment withMeetingPlace(String name, String city) {
        return new Commitment(itineraryItemId, title, startsAt, requiredArrivalAt, destination, timeZone, timezoneSource,
                arrivalPolicy, arrivalLeadMinutes, destinationSource, scheduledLocalStart, name, city);
    }
}
