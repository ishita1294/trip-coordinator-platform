package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.model.Reservation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * Suggests trip destinations from confirmed bookings. Bookings in the same city become one suggestion that runs from the
 * first booking date to the last. The city and country must be stated facts; they are never worked out from address text,
 * because an address such as "8 Sample Road, Sampleton" or "Block 5, Sampleton, Exampleshire 12345" cannot be split reliably.
 * Nothing is saved: the traveller reviews each suggestion and adds it through the normal destinations screen.
 */
public final class DestinationSuggestions {

    public record Suggestion(String name, String country, LocalDate arrivalDate, LocalDate departureDate,
                             String timezone, List<Long> bookingIds) {}

    record CityAndCountry(String city, String country) {}

    private DestinationSuggestions() {}

    public static List<Suggestion> from(List<Reservation> bookings, List<Destination> existing) {
        return from(bookings, existing, DestinationSuggestions::statedCityAndCountry);
    }

    static List<Suggestion> from(List<Reservation> bookings, List<Destination> existing,
                                 Function<Reservation, Optional<CityAndCountry>> cityAndCountryOf) {
        var groups = new LinkedHashMap<String, List<Reservation>>();
        var places = new LinkedHashMap<String, CityAndCountry>();
        for (var booking : bookings) {
            var place = cityAndCountryOf.apply(booking);
            if (place.isEmpty())
                continue;
            var key = place.get().city().toLowerCase(Locale.ROOT) + "|" + place.get().country().toLowerCase(Locale.ROOT);
            places.putIfAbsent(key, place.get());
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(booking);
        }
        var suggestions = new ArrayList<Suggestion>();
        groups.forEach((key, members) -> {
            if (!alreadyAdded(places.get(key), existing))
                suggestions.add(suggestionFor(places.get(key), members));
        });
        return suggestions;
    }

    /**
     * The city and country the booking states. Bookings do not store these yet (only a name, an address and coordinates),
     * so this returns nothing and no destination is suggested. Once the readings carry a city and country, read them here.
     */
    static Optional<CityAndCountry> statedCityAndCountry(Reservation booking) {
        return Optional.empty();
    }

    private static boolean alreadyAdded(CityAndCountry place, List<Destination> existing) {
        return existing.stream().anyMatch(d -> d.getName() != null && d.getName().equalsIgnoreCase(place.city()));
    }

    private static Suggestion suggestionFor(CityAndCountry place, List<Reservation> members) {
        LocalDate first = null, last = null;
        for (var booking : members) {
            var start = booking.getStartDateTime().toLocalDate();
            var end = booking.getEndDateTime() == null ? start : booking.getEndDateTime().toLocalDate();
            first = first == null || start.isBefore(first) ? start : first;
            last = last == null || end.isAfter(last) ? end : last;
        }
        var ids = members.stream().map(Reservation::getId).toList();
        return new Suggestion(place.city(), place.country(), first, last, sharedTimeZone(members), ids);
    }

    private static String sharedTimeZone(List<Reservation> members) {
        var zones = members.stream().map(Reservation::getScheduleTimeZone).distinct().toList();
        return zones.size() == 1 ? zones.get(0) : null;
    }
}
