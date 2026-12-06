package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.model.TripInvite;
import com.ishita.tripcoordinatorplatform.model.TripInviteStatus;

import java.time.Instant;

public record TripInviteResponse(
        Long id,
        Long tripId,
        String tripName,
        String email,
        String invitedBy,
        TripInviteStatus status,
        Instant createdAt,
        Instant respondedAt
) {
    public static TripInviteResponse from(TripInvite invite) {
        return new TripInviteResponse(invite.getId(), invite.getTrip().getId(), invite.getTrip().getName(),
                invite.getEmail(), invite.getInvitedBy().getName(), invite.getStatus(), invite.getCreatedAt(),
                invite.getRespondedAt());
    }
}
