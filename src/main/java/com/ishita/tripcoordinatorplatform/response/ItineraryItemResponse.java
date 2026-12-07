package com.ishita.tripcoordinatorplatform.response;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;

import java.util.List;

/** An itinerary item as the screen gets it: the item's own fields plus who is going. */
public record ItineraryItemResponse(
        @JsonUnwrapped ItineraryItem item,
        List<Going> participants
) {
    public record Going(Long memberId, String name) {
    }
}
