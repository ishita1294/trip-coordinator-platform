package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.Destination;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

final class DestinationDays {
    private DestinationDays() {}

    /** The destination the day falls in; a trip with a single destination always uses it. */
    static Optional<Destination> covering(List<Destination> all, LocalDate day) {
        var matches = all.stream().filter(d -> !day.isBefore(d.getArrivalDate())
                && (d.getDepartureDate() == null || !day.isAfter(d.getDepartureDate()))).toList();
        if (matches.isEmpty() && all.size() == 1)
            return Optional.of(all.getFirst());
        return matches.stream().findFirst();
    }
}
