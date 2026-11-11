package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Works out which time zone a trip is "in" right now, using the time zones saved on its destinations.
 * It never guesses: if the trip has no usable zone, or is split across zones with no clear current one,
 * the answer is empty.
 */
@Component
public class TripTimeZone {
    private final DestinationRepository destinations;

    public TripTimeZone(DestinationRepository destinations) {
        this.destinations = destinations;
    }

    /** The trip's local time zone at the given moment, or empty when it cannot be told for certain. */
    public Optional<ZoneId> at(Long tripId, Instant now) {
        List<Destination> known = destinations.findByTrip_Id(tripId).stream()
                .filter(destination -> zoneOf(destination) != null).toList();
        Set<ZoneId> all = zonesOf(known);
        if (all.size() == 1) return Optional.of(all.iterator().next());
        Set<ZoneId> current = zonesOf(known.stream().filter(destination -> isStayingThere(destination, now)).toList());
        return current.size() == 1 ? Optional.of(current.iterator().next()) : Optional.empty();
    }

    private Set<ZoneId> zonesOf(List<Destination> list) {
        return list.stream().map(this::zoneOf).collect(Collectors.toSet());
    }

    private boolean isStayingThere(Destination destination, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, zoneOf(destination));
        boolean arrived = !today.isBefore(destination.getArrivalDate());
        boolean notLeft = destination.getDepartureDate() == null || !today.isAfter(destination.getDepartureDate());
        return arrived && notLeft;
    }

    private ZoneId zoneOf(Destination destination) {
        String text = destination.getTimezone();
        if (text == null || text.isBlank()) return null;
        try {
            return ZoneId.of(text.trim());
        } catch (DateTimeException notAZone) {
            return null;
        }
    }
}
