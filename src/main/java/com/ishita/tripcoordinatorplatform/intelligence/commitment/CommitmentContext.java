package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import java.util.Map;

public record CommitmentContext(Long userId, String fallbackTimeZone, Selection selection, Map<Long, String> timeZoneClarifications) {
    public record Selection(Long itineraryItemId, Coordinates destination, String timeZone,
                            Integer arrivalLeadMinutes, String placeId) {
        public static Selection forItem(Long itineraryItemId) {
            return new Selection(itineraryItemId, null, null, null, null);
        }
    }
}
