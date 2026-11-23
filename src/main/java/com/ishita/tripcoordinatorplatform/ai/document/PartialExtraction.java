package com.ishita.tripcoordinatorplatform.ai.document;

import java.util.List;

public record PartialExtraction(SplitCallTarget target, List<TourReading.Booking> bookings,
        List<SupplementalReadingFact> supplementalFacts, String coverageWarning, String providerResponseId,
        CallStats stats, int droppedSupplementalFacts) {
    public PartialExtraction {
        bookings = List.copyOf(bookings);
        supplementalFacts = List.copyOf(supplementalFacts);
    }
}
