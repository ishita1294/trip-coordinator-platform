package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Plain wording for pointing at an itinerary item in a message the traveler reads, by its title and date and time. It exists
 * so that messages never show internal item numbers or machine-style timestamps.
 */
public final class ItemWording {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private ItemWording() {}

    /** "12 Nov, 08:00". */
    public static String dayAndTime(LocalDateTime time) {
        return time.format(DAY) + ", " + time.format(CLOCK);
    }

    /** "Amber Fort tour (12 Nov, 08:00)", or just the title when no start time is known; "A booking" when it has no title. */
    public static String titleWithTime(String title, LocalDateTime start) {
        String name = title == null || title.isBlank() ? "A booking" : title.strip();
        return start == null ? name : name + " (" + dayAndTime(start) + ")";
    }
}
