package com.ishita.tripcoordinatorplatform.intelligence.planning;

import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ExplorationHoursStore {
    public record Saved(ExplorationHours hours, long version) {}

    private record TripDates(LocalDate start, LocalDate end) {}

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public ExplorationHoursStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Saved read(Long trip, Long user) {
        return jdbc.query("select preferences::text,version from explore_personal_hours where trip_id=? and user_id=?",
                (rs, n) -> new Saved(decode(rs.getString(1)), rs.getLong(2)), trip, user).stream().findFirst()
                .orElse(new Saved(ExplorationHours.defaults(), 0));
    }

    public static ExplorationHours decode(String value) {
        return value == null ? ExplorationHours.defaults() : JsonMapper.builder().build().readValue(value, ExplorationHours.class);
    }

    @Transactional
    public Saved save(Long trip, Long actor, Saved requested) {
        if (requested == null || requested.hours() == null || requested.version() < 0)
            throw new IllegalArgumentException("Supply exploration hours and their current version.");
        TripDates dates = lockMemberAndReadDates(trip, actor);
        checkOverrideDates(requested.hours(), dates);
        checkLocalTimes(requested.hours(), dates);
        if (write(trip, actor, requested) != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Exploration hours changed. Reload before saving.");
        return new Saved(requested.hours(), requested.version() + 1);
    }

    private TripDates lockMemberAndReadDates(Long trip, Long actor) {
        var dates = jdbc.query("select t.start_date,t.end_date from trip_members m join trip t on t.id=m.trip_id "
                + "where m.trip_id=? and m.user_id=? for update of m",
                (rs, n) -> new TripDates(rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class)), trip, actor);
        if (dates.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found");
        return dates.getFirst();
    }

    private static void checkOverrideDates(ExplorationHours hours, TripDates dates) {
        if (hours.overrides().keySet().stream().anyMatch(date -> date.isBefore(dates.start()) || date.isAfter(dates.end())))
            throw new IllegalArgumentException(
                    "Overrides must start on a trip date; the final day may explicitly end the next day.");
    }

    private static void checkLocalTimes(ExplorationHours hours, TripDates dates) {
        for (var date = dates.start(); !date.isAfter(dates.end()); date = date.plusDays(1)) {
            var day = hours.day(date);
            String zone = day.timeZone() == null ? hours.timeZone() : day.timeZone();
            if (zone == null) continue;
            var rules = ZoneId.of(zone).getRules();
            if (rules.getValidOffsets(date.atTime(day.dayStart())).size() != 1
                    || rules.getValidOffsets(date.plusDays(day.endDayOffset()).atTime(day.dayEnd())).size() != 1)
                throw new IllegalArgumentException("Exploration hours on " + date
                        + " contain an ambiguous or nonexistent local time. Use a day override.");
        }
    }

    private int write(Long trip, Long actor, Saved requested) {
        String hours = json.writeValueAsString(requested.hours());
        if (requested.version() == 0)
            return jdbc.update("insert into explore_personal_hours(trip_id,user_id,preferences,version) "
                    + "values(?,?,cast(? as jsonb),1) on conflict(trip_id,user_id) do nothing", trip, actor, hours);
        return jdbc.update("update explore_personal_hours set preferences=cast(? as jsonb),version=version+1,updated_at=now() "
                + "where trip_id=? and user_id=? and version=?", hours, trip, actor, requested.version());
    }
}
