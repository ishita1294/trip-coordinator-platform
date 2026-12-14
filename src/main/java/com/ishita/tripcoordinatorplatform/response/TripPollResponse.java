package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.model.TripPollStatus;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

public record TripPollResponse(
        Long id,
        Long tripId,
        String timeZone,
        Instant decideBy,
        TripPollStatus status,
        String createdBy,
        boolean createdByMe,
        boolean voted,
        Long myOptionId,
        List<Option> options,
        List<Voter> noneVotes,
        Instant createdAt,
        String notAddedReason,
        Long itineraryItemId,
        boolean canJoin,
        String note
) {
    public record Option(Long id, String placeId, String placeName, LocalDateTime startDateTime, LocalDateTime endDateTime,
                         List<Voter> votes, boolean winner) {
    }

    public record Voter(Long tripMemberId, String name) {
    }
}
