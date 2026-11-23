package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** So messages never show internal item numbers or machine timestamps. */
public final class ItemWording {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private ItemWording() {}

    public static String dayAndTime(LocalDateTime time) {
        return time.format(DAY) + ", " + time.format(CLOCK);
    }

    public static String titleWithTime(String title, LocalDateTime start) {
        String name = title == null || title.isBlank() ? "A booking" : title.strip();
        return start == null ? name : name + " (" + dayAndTime(start) + ")";
    }
}
