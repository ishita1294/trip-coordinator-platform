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
 * because an address such as "8 Civil Lines, Indore" or "Sector 5, Noida, Uttar Pradesh 201301" cannot be split reliably.
 * Nothing is saved: the traveller reviews each suggestion and adds it through the normal destinations screen.
 */
public final class DestinationSuggestions {

    /** One suggested destination, and the bookings it was worked out from. */
    public record Suggestion(String name, String country, LocalDate arrivalDate, LocalDate departureDate,
                             String timezone, List<Long> bookingIds) {}

    /** A city and country that a booking states as facts. */
    record CityAndCountry(String city, String country) {}

    private DestinationSuggestions() {}

    /** Groups the bookings by city and drops any city the trip already has as a destination. */
    public static List<Suggestion> from(List<Reservation> bookings, List<Destination> existing) {
        return from(bookings, existing, DestinationSuggestions::statedCityAndCountry);
    }

    /** Same, but the caller says where each booking's city and country come from (the tests use this). */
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

    /** True when the trip already has a destination with this city name. */
    private static boolean alreadyAdded(CityAndCountry place, List<Destination> existing) {
        return existing.stream().anyMatch(d -> d.getName() != null && d.getName().equalsIgnoreCase(place.city()));
    }

    /** Builds one suggestion: earliest start to latest end, and a time zone only if every booking states the same one. */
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

    /** The one time zone all the bookings agree on; empty (null) if any booking has none or they differ. */
    private static String sharedTimeZone(List<Reservation> members) {
        var zones = members.stream().map(Reservation::getScheduleTimeZone).distinct().toList();
        return zones.size() == 1 ? zones.get(0) : null;
    }
}
