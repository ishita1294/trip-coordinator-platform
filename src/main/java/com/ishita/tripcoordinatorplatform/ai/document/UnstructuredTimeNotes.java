package com.ishita.tripcoordinatorplatform.ai.document;

import com.ishita.tripcoordinatorplatform.ai.document.BookingFact.Status;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spots clock times that any clear fact of a booking mentions in its text but none of its time fields hold, such as a
 * hotel pickup at 05:00 written only in the instructions. It exists so that a time the document states is
 * never silently lost: the screen shows each one as a plain note. The notes never block confirmation and the
 * check does not depend on any particular document or wording, only on what the time fields contain.
 */
public final class UnstructuredTimeNotes {
    /** Either "5 pm" / "10:30 AM" (groups 1-3) or a 24-hour "05:00" (groups 4-5). */
    private static final Pattern CLOCK = Pattern.compile(
            "(?<![\\d:.])(\\d{1,2})(?::([0-5]\\d))?\\s*([AaPp])\\.?[Mm]\\.?(?![A-Za-z])"
                    + "|(?<![\\d:.])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])");
    /** A UTC or GMT offset such as "UTC+05:30" or a bare "+05:30" is a time-zone label, not a clock time. */
    private static final Pattern OFFSET = Pattern.compile("(?i)(?:UTC|GMT)\\s*[+\\-\u2212]\\s*\\d{1,2}(?::?[0-5]\\d)?|\\+\\d{1,2}:[0-5]\\d");
    /** Facts that only name something (the tour, its operator, reference, zone, status, links); their quotes are not scanned. */
    private static final Set<String> LABEL_FIELDS = Set.of("name", "provider", "bookingReference", "timezone", "lifecycle", "replaces");
    private static final int EXCERPT_REACH = 45;
    private static final JsonMapper MAPPER = new JsonMapper();

    private UnstructuredTimeNotes() {}

    /** One plain-language note per distinct time that appears in the free text but in no time field. */
    public static List<String> notes(TourReading.Booking booking) {
        if (booking == null || isHistorical(booking)) return List.of();
        Set<Integer> structured = structuredMinutes(booking);
        var found = new LinkedHashMap<Integer, String>();
        freeText(booking).forEach((label, texts) -> texts.forEach(text -> collect(text, label, structured, found)));
        var notes = new ArrayList<String>();
        found.forEach((minute, note) -> notes.add(note));
        return notes;
    }

    /** A cancelled or replaced booking is shown only as history, so its leftover times are not worth a note. */
    private static boolean isHistorical(TourReading.Booking booking) {
        var lifecycle = booking.lifecycle();
        if (lifecycle == null || lifecycle.status() != Status.CLEAR || lifecycle.value() == null) return false;
        return lifecycle.value() == ReadingBookingLifecycle.State.CANCELLED
                || lifecycle.value() == ReadingBookingLifecycle.State.SUPERSEDED;
    }

    private static void collect(String text, String label, Set<Integer> structured, Map<Integer, String> found) {
        Matcher match = CLOCK.matcher(maskOffsets(text));
        while (match.find()) {
            int minute = minuteOfDay(match);
            if (structured.contains(minute) || found.containsKey(minute)) continue;
            found.put(minute, note(minute, label, excerpt(text, match.start(), match.end())));
        }
    }

    /** Blanks out UTC offsets (keeping the text length, so the excerpt still lines up) before looking for clock times. */
    private static String maskOffsets(String text) {
        return OFFSET.matcher(text).replaceAll(found -> " ".repeat(found.group().length()));
    }

    private static String note(int minute, String label, String excerpt) {
        return String.format("The document also gives %02d:%02d in the %s (\"%s\"), but no time field of this booking holds it.",
                minute / 60, minute % 60, label, excerpt);
    }

    private static int minuteOfDay(Matcher match) {
        if (match.group(1) != null) {
            int hour = Integer.parseInt(match.group(1)) % 12;
            int minute = match.group(2) == null ? 0 : Integer.parseInt(match.group(2));
            boolean afternoon = Character.toLowerCase(match.group(3).charAt(0)) == 'p';
            return (hour + (afternoon ? 12 : 0)) * 60 + minute;
        }
        return Integer.parseInt(match.group(4)) * 60 + Integer.parseInt(match.group(5));
    }

    /** A short stretch of the original wording around the time, so the reader can see where it came from. */
    private static String excerpt(String text, int from, int to) {
        int start = Math.max(0, from - EXCERPT_REACH);
        int end = Math.min(text.length(), to + EXCERPT_REACH);
        String piece = text.substring(start, end).replaceAll("\\s+", " ").trim();
        return (start > 0 ? "…" : "") + piece + (end < text.length() ? "…" : "");
    }

    /** Every time of day held by the start, end, required arrival or any time rule, including competing readings. */
    private static Set<Integer> structuredMinutes(TourReading.Booking b) {
        var minutes = new LinkedHashSet<Integer>();
        for (var fact : List.of(b.start(), b.end(), b.requiredArrival())) addMoments(fact, minutes);
        if (b.temporalConstraints() != null)
            for (var rule : b.temporalConstraints()) addRule(rule.fact(), minutes);
        return minutes;
    }

    private static void addMoments(ReadingFact<TourBookingFacts.LocalMoment> fact, Set<Integer> minutes) {
        if (fact == null) return;
        addMoment(fact.value(), minutes);
        if (fact.alternatives() != null) fact.alternatives().forEach(m -> addMoment(m, minutes));
    }

    private static void addRule(ReadingFact<ReadingTimeRule.Requirement> fact, Set<Integer> minutes) {
        if (fact == null) return;
        addRequirement(fact.value(), minutes);
        if (fact.alternatives() != null) fact.alternatives().forEach(r -> addRequirement(r, minutes));
    }

    private static void addRequirement(ReadingTimeRule.Requirement rule, Set<Integer> minutes) {
        if (rule == null) return;
        for (var boundary : java.util.Arrays.asList(rule.lower(), rule.upper()))
            if (boundary != null) addMoment(boundary.moment(), minutes);
    }

    private static void addMoment(TourBookingFacts.LocalMoment moment, Set<Integer> minutes) {
        if (moment != null && moment.time() != null) minutes.add(moment.time().getHour() * 60 + moment.time().getMinute());
    }

    /**
     * The text of every clear fact on the booking, keyed by the readable name of the field it belongs to. Nothing is
     * picked from a fixed list: any fact the model filled in, now or in a future contract, is read the same way.
     */
    private static Map<String, List<String>> freeText(TourReading.Booking b) {
        var texts = new LinkedHashMap<String, List<String>>();
        collectFacts(MAPPER.valueToTree(b), null, texts);
        return texts;
    }

    /** Walks the booking's data and, at every fact (an object with status, value and evidence), gathers its text. */
    private static void collectFacts(JsonNode node, String field, Map<String, List<String>> texts) {
        if (node.isArray()) {
            node.forEach(child -> collectFacts(child, field, texts));
            return;
        }
        if (!node.isObject()) return;
        if (node.has("status") && node.has("value") && node.has("evidence")) {
            if ("CLEAR".equals(node.path("status").asString(""))) gatherFactText(node, field, texts);
            return;
        }
        node.properties().forEach(entry -> collectFacts(entry.getValue(), "fact".equals(entry.getKey()) ? field : entry.getKey(), texts));
    }

    /**
     * The fact's own text values, plus its quoted source passages when the fact holds descriptive text. The quotes of a
     * plain date, time, number or naming fact are skipped: they only repeat the value, often beside other times.
     */
    private static void gatherFactText(JsonNode fact, String field, Map<String, List<String>> texts) {
        var gathered = texts.computeIfAbsent(readable(field), key -> new ArrayList<>());
        textValues(fact.path("value"), gathered);
        if (!LABEL_FIELDS.contains(field) && holdsDescriptiveText(fact.path("value")))
            fact.path("evidence").forEach(evidence -> textValues(evidence.path("quotation"), gathered));
    }

    /** True when some text in the value contains a lower-case letter, which dates, times, numbers and ENUM_LABELS never do. */
    private static boolean holdsDescriptiveText(JsonNode value) {
        if (value.isString()) return value.asString("").chars().anyMatch(Character::isLowerCase);
        for (var child : value) if (holdsDescriptiveText(child)) return true;
        return false;
    }

    private static void textValues(JsonNode node, List<String> into) {
        if (node.isString()) {
            if (!node.asString("").isBlank()) into.add(node.asString(""));
        } else node.forEach(child -> textValues(child, into));
    }

    /** "endingPoint" becomes "ending location" and any other field name is spelled out in lower-case words. */
    private static String readable(String field) {
        if (field == null) return "details";
        return switch (field) {
            case "endingPoint" -> "ending location";
            case "meetingPoint" -> "meeting point";
            case "temporalConstraints" -> "time rules";
            default -> field.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase();
        };
    }
}
