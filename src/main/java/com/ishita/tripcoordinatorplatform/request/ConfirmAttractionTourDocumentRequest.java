package com.ishita.tripcoordinatorplatform.request;

import java.util.List;
import java.time.LocalDateTime;

/** Reviews that change nothing stay compatible; changed facts require an explicitly accepted source assessment. */
public record ConfirmAttractionTourDocumentRequest(List<Long> participantIds,Long extractionId,List<ArrivalReview> arrivalReviews,
        List<EndingReview> endingReviews, CorrectionAcceptance correctionAcceptance,List<EndingReview> endpointClarifications,
        List<Integer> selectedBookingIndexes,String acceptedStateToken) {
    public ConfirmAttractionTourDocumentRequest(List<Long> participantIds){
        this(participantIds,null,List.of(),List.of(),null,List.of(),null,null);
    }
    public record CorrectionAcceptance(Long reviewId, long version) {}
    public record EndingReview(Integer bookingIndex,String choice,com.ishita.tripcoordinatorplatform.model.Location location) {}
    public record ArrivalReview(Integer bookingIndex,LocalDateTime requiredArrivalLocal,String timeZone) {}
}
