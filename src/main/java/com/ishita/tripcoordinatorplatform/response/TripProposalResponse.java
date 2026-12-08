package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.model.ProposalVote;
import com.ishita.tripcoordinatorplatform.model.TripProposalStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record TripProposalResponse(
        Long id,
        Long tripId,
        String title,
        LocalDateTime startDateTime,
        LocalDateTime endDateTime,
        String timeZone,
        LocalDate decideBy,
        TripProposalStatus status,
        boolean needsDecision,
        String proposedBy,
        boolean proposedByMe,
        int yesCount,
        int noCount,
        ProposalVote myVote,
        List<Voter> votes,
        Instant createdAt,
        Instant decidedAt,
        Long itineraryItemId,
        String placeId,
        String placeName
) {
    public record Voter(Long tripMemberId, String name, ProposalVote vote) {
    }
}
