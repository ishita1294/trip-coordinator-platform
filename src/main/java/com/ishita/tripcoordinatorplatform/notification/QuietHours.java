package com.ishita.tripcoordinatorplatform.notification;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

/** Between 22:00 and 07:00 local time ordinary messages wait until 07:00. Urgent ones, and ones with no known zone, are not held. */
public final class QuietHours {
    static final LocalTime QUIET_STARTS = LocalTime.of(22, 0);
    static final LocalTime QUIET_ENDS = LocalTime.of(7, 0);

    private QuietHours() {
    }

    public static Instant showFrom(Instant created, ZoneId zone, boolean urgent) {
        if (urgent || zone == null) return created;
        var local = created.atZone(zone);
        LocalTime time = local.toLocalTime();
        if (time.isBefore(QUIET_ENDS)) return morningOf(local.toLocalDate(), zone);
        if (!time.isBefore(QUIET_STARTS)) return morningOf(local.toLocalDate().plusDays(1), zone);
        return created;
    }

    private static Instant morningOf(LocalDate day, ZoneId zone) {
        return day.atTime(QUIET_ENDS).atZone(zone).toInstant();
    }
}
