package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Exact confirmed booking evidence; clock times never imply a guessed date or timezone. */
public final class ConfirmedArrivalEvidence {
    private ConfirmedArrivalEvidence() {}

    public enum IssueKind { TIME_ZONE_NEEDED, OTHER }

    public record Evidence(Integer leadMinutes, String issue, IssueKind kind) {
        public Evidence(Integer leadMinutes, String issue) {
            this(leadMinutes, issue, issue == null ? null : IssueKind.OTHER);
        }
    }

    public record Source(String json, Integer bookingIndex, Instant reviewedArrivalAt) {
        public Evidence resolve(LocalDateTime start, String zone) {
            return reviewedArrivalAt != null ? reviewed(reviewedArrivalAt, start, zone) : inspect(json, bookingIndex, start, zone);
        }
    }

    private static final Pattern EARLY = Pattern.compile("(?i)\\barriv(?:e|al)\\s+(?:at least\\s+)?(\\d{1,4})[ "
            + "-]+minutes?\\s+(?:early|before)\\b|\\b(\\d{1,4})[ -]+minutes?\\s+arrival buffer\\s+before\\b|\\b(\\d{1,4})[ "
            + "-]+minutes?\\s+before (?:the )?(?:tour|activity) starts?\\b");
    private static final Pattern CLOCK = Pattern.compile(
            "(?i)\\b(?:arrive\\s+(?:at\\s+the\\s+meeting\\s+point\\s+)?by|required\\s+arrival(?:\\s+time)"
            + "?\\s*[:=]?)\\s*(?:(\\d{4}-\\d{2}-\\d{2})[ T,]+)?(\\d{1,2})(?::(\\d{2}))?(?![ -]+minutes?\\b)"
            + "\\s*([ap]\\.?m\\.?)?(?:\\s+(IST|UTC|GMT|[A-Za-z_]+/[A-Za-z_/]+|(?-i:[A-Z]{2,5})))?\\b(?![ -]+minutes?\\b)");
    private static final Pattern ARRIVAL_TEXT = Pattern.compile(
            "(?i)\\b(?:arrive\\s+(?:at\\s+the\\s+meeting\\s+point\\s+)?by|required\\s+arrival)\\b");

    public static Evidence inspect(String json, Integer index, LocalDateTime start, String zone) {
        if (json == null || index == null || index < 0) return new Evidence(null, null);
        try {
            var bookings = JsonMapper.builder().build().readTree(json).path("bookings");
            if (!bookings.isArray() || index >= bookings.size())
                return issue("We could not match this booking to the uploaded document. Please check the booking details.");
            return inspectBooking(bookings.path(index), start, zone);
        } catch (Exception invalid) {
            return issue("We could not work out the arrival time because of a daylight-saving change or an unclear time. "
                    + "Please check it.");
        }
    }

    private static Evidence inspectBooking(JsonNode booking, LocalDateTime start, String zone) {
        String instructions = booking.path("instructions").asText("");
        Set<Integer> values = new HashSet<>();
        Evidence problem = addExplicitLead(booking, values);
        if (problem == null) problem = addRelativeLeads(instructions, values);
        if (problem == null) problem = addClockLeads(instructions, start, zone, values);
        if (problem != null) return problem;
        boolean readable = EARLY.matcher(instructions).find() || CLOCK.matcher(instructions).find();
        if (!readable && ARRIVAL_TEXT.matcher(instructions).find())
            return issue("The document mentions when to arrive, but we could not read it clearly. Please check how early to "
                    + "arrive.");
        if (values.size() > 1) return issue("The document gives two different arrival times. Please choose the right one.");
        return new Evidence(values.isEmpty() ? null : values.iterator().next(), null);
    }

    private static Evidence addExplicitLead(JsonNode booking, Set<Integer> values) {
        var explicit = booking.path("arrivalLeadMinutes");
        if (explicit.isMissingNode() || explicit.isNull()) return null;
        if (!explicit.isIntegralNumber() || !explicit.canConvertToInt() || !valid(explicit.intValue()))
            return issue("The arrival time read from the document does not look right. Please check how early to arrive.");
        values.add(explicit.intValue());
        return null;
    }

    private static Evidence addRelativeLeads(String instructions, Set<Integer> values) {
        var relative = EARLY.matcher(instructions);
        while (relative.find()) {
            String digits = relative.group(1) != null ? relative.group(1)
                    : relative.group(2) != null ? relative.group(2) : relative.group(3);
            int lead = Integer.parseInt(digits);
            if (!valid(lead))
                return issue("The document says to arrive a number of minutes early that does not look right. Please check "
                        + "how early to arrive.");
            values.add(lead);
        }
        return null;
    }

    private static Evidence addClockLeads(String instructions, LocalDateTime start, String zone, Set<Integer> values) {
        var clocks = CLOCK.matcher(instructions);
        while (clocks.find()) {
            Evidence problem = addClockLead(clocks, start, zone, values);
            if (problem != null) return problem;
        }
        return null;
    }

    private static Evidence addClockLead(Matcher clock, LocalDateTime start, String zone, Set<Integer> values) {
        // Compatibility helper has no schedule context. Production always supplies it.
        if (start == null)
            return values.isEmpty() ? issue("The document gives a time to arrive by, but this activity has no confirmed "
                    + "start. Please confirm the date and time.") : null;
        int hour = Integer.parseInt(clock.group(2));
        int minute = clock.group(3) == null ? 0 : Integer.parseInt(clock.group(3));
        String meridiem = clock.group(4);
        if (isUnclear(clock, hour, minute, meridiem))
            return issue("The time to arrive by in the document is unclear. Please confirm the full date and time.");
        if (meridiem != null) hour = hour % 12 + (meridiem.toLowerCase(Locale.ROOT).startsWith("p") ? 12 : 0);
        var date = clock.group(1) == null ? start.toLocalDate() : LocalDate.parse(clock.group(1));
        var arrival = date.atTime(hour, minute);
        if (clock.group(1) == null && arrival.isAfter(start))
            return issue("The time to arrive by may be on the day before the activity. Please confirm the arrival date.");
        if (zone == null || zone.isBlank())
            return new Evidence(null, "Please confirm the time zone of this activity so we can work out when to arrive.",
                    IssueKind.TIME_ZONE_NEEDED);
        var startAt = strict(start, zone);
        var arrivalAt = strict(arrival, zone);
        String label = clock.group(5);
        if (label != null && !matchesZone(label, zone, arrivalAt))
            return issue("The time zone given for arrival does not match the activity's time zone. Please check both.");
        long seconds = Duration.between(arrivalAt, startAt).getSeconds();
        if (!isWholeMinutesBefore(seconds))
            return issue("The arrival time must be before the activity starts, in whole minutes. Please check it.");
        values.add((int) (seconds / 60));
        return null;
    }

    private static boolean isUnclear(Matcher clock, int hour, int minute, String meridiem) {
        if (minute > 59) return true;
        if (meridiem != null) return hour < 1 || hour > 12;
        boolean looksLikeTwelveHour = hour > 0 && hour <= 12 && !clock.group(2).startsWith("0");
        return hour > 23 || clock.group(3) == null || looksLikeTwelveHour;
    }

    private static boolean isWholeMinutesBefore(long seconds) {
        return seconds >= 0 && seconds / 60 <= Integer.MAX_VALUE && seconds % 60 == 0;
    }

    public static Evidence reviewed(Instant arrival, LocalDateTime start, String zone) {
        try {
            long seconds = Duration.between(arrival, strict(start, zone)).getSeconds();
            if (!isWholeMinutesBefore(seconds))
                return issue("The arrival time you confirmed no longer fits the activity's start. Please check it again.");
            return new Evidence((int) (seconds / 60), null);
        } catch (Exception invalid) {
            return issue("We need the activity's time zone and start time to check the arrival time you confirmed. "
                    + "Please add them.");
        }
    }

    private static Instant strict(LocalDateTime local, String zone) {
        var offsets = ZoneId.of(zone).getRules().getValidOffsets(local);
        if (offsets.size() != 1) throw new IllegalArgumentException("Local time is ambiguous or nonexistent.");
        return local.toInstant(offsets.getFirst());
    }

    private static boolean matchesZone(String label, String zone, Instant at) {
        if (label.equalsIgnoreCase("IST")) return zone.equals("Asia/Kolkata");
        if (label.equalsIgnoreCase("UTC") || label.equalsIgnoreCase("GMT"))
            return ZoneId.of(zone).getRules().getOffset(at).equals(ZoneOffset.UTC);
        if (label.contains("/")) return label.equals(zone);
        return label.equalsIgnoreCase(DateTimeFormatter.ofPattern("z", Locale.ENGLISH).format(at.atZone(ZoneId.of(zone))));
    }

    public record Review(int bookingIndex, LocalDateTime requiredArrivalLocal, String timeZone, String issue) {}

    public static List<Review> review(String json) {
        var bookings = JsonMapper.builder().build().readTree(json).path("bookings");
        if (!bookings.isArray()) return List.of();
        var result = new ArrayList<Review>();
        for (int i = 0; i < bookings.size(); i++) result.add(reviewBooking(json, bookings.path(i), i));
        return List.copyOf(result);
    }

    private static Review reviewBooking(String json, JsonNode booking, int index) {
        String zone = booking.path("timezone").asText(null);
        try {
            var date = LocalDate.parse(booking.path("startDate").asText());
            var start = date.atTime(LocalTime.parse(booking.path("startTime").asText()));
            var evidence = inspect(json, index, start, zone);
            return new Review(index, requiredArrival(evidence, start, zone), zone, evidence.issue());
        } catch (Exception invalid) {
            return new Review(index, null, zone, "Resolve the activity date/time and timezone before reviewing arrival.");
        }
    }

    private static LocalDateTime requiredArrival(Evidence evidence, LocalDateTime start, String zone) {
        if (evidence.leadMinutes() == null) return null;
        if (zone == null) return start.minusMinutes(evidence.leadMinutes());
        var arrival = strict(start, zone).minusSeconds(evidence.leadMinutes() * 60L);
        return LocalDateTime.ofInstant(arrival, ZoneId.of(zone));
    }

    private static boolean valid(int value) {
        return value >= 0;
    }

    private static Evidence issue(String text) {
        return new Evidence(null, text);
    }
}
