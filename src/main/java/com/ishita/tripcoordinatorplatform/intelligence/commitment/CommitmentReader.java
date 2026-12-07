package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemFlexibility;
import com.ishita.tripcoordinatorplatform.model.ReservationStatus;
import com.ishita.tripcoordinatorplatform.model.ReservationType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Plain records, never entities; no map-provider content is kept. */
@Service
public class CommitmentReader {
    enum TimeZoneSource { DESTINATION, RESERVATION, FLIGHT_SEGMENT, ITEM }

    public record EndingEvidence(Long reservationId, Coordinates coordinates, String name, String address,
                                 String placeId, long version, boolean confirmed) {}

    /** Field names and order are part of the schedule revision fingerprint; do not rename or reorder. */
    public record Scheduled(Long id, String title, LocalDateTime start, String timeZone, String zoneSource,
                            Coordinates coordinates, String placeName, String address, String locality,
                            boolean flight, LocalDateTime end, String endTimeZone, Long reservationId,
                            Integer documentedArrivalLeadMinutes, boolean hard, String arrivalRequirementIssue,
                            ConfirmedArrivalEvidence.Source arrivalSource, EndingEvidence endingEvidence,
                            String googlePlaceId) {

        public Scheduled withArrivalZone(String zone) {
            if (arrivalSource == null) return this;
            var evidence = arrivalSource.resolve(start, zone);
            return new Scheduled(id, title, start, timeZone, zoneSource, coordinates, placeName, address, locality,
                    flight, end, endTimeZone, reservationId, evidence.leadMinutes(), hard, evidence.issue(),
                    arrivalSource, endingEvidence, googlePlaceId);
        }
    }

    public record Unassigned(Long id, LocalDateTime start, LocalDateTime end) {}

    public record SourceSnapshot(LocalDate tripStart, LocalDate tripEnd, List<Scheduled> assigned,
                                 List<Unassigned> unassigned, String explorationHours, long hoursVersion) {}

    private record Row(LocalDate tripStart, LocalDate tripEnd, String explorationHours, long hoursVersion,
                       Scheduled scheduled, Unassigned unassigned) {}

    private record BookingLocation(String address, Coordinates coordinates) {}

    private record Zone(String id, TimeZoneSource source) {}

    private static final String ENDING_SOURCE_UNKNOWN = "UNKNOWN";
    private static final String NOT_A_MEMBER = "Traveler must belong to this trip";

    private final JdbcTemplate jdbc;

    public CommitmentReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Only the first flight segment is joined; EXISTS flags stop an item with several participants repeating. */
    static final String SQL = """
        SELECT
            t.start_date,
            t.end_date,
            -- the viewer's own saved exploring hours, and how many times they have been saved
            h.preferences::text exploration_hours,
            coalesce(h.version, 0) hours_version,
            i.id,
            i.title,
            i.start_date_time,
            i.end_date_time,
            i.flexibility,
            -- the zone saved on the item itself, used when its booking does not give one
            i.time_zone item_time_zone,
            -- where the activity ends: the saved answer, or else what the booking itself reported
            coalesce(r.ending_location_name, u.reported_name) ending_location_name,
            coalesce(r.ending_location_address, u.reported_address) ending_location_address,
            r.ending_location_latitude,
            r.ending_location_longitude,
            r.ending_place_id,
            -- the Google place the traveller confirmed as the meeting place (its ID only)
            r.meeting_place_id,
            r.ending_location_source,
            r.ending_location_version,
            r.ending_location_reviewed_at,
            r.required_arrival_at,
            r.id reservation_id,
            r.type reservation_type,
            r.status reservation_status,
            r.name reservation_name,
            -- the confirmed document, used to read any arrival rule such as arrive 15 minutes early
            e.extracted_data confirmed_booking_data,
            r.confirmed_booking_index,
            r.location,
            r.schedule_time_zone,
            r.location_name,
            r.location_address,
            r.location_latitude,
            r.location_longitude,
            a.name activity_name,
            -- the Google place an activity was added with from Explore (its ID only)
            a.google_place_id activity_place_id,
            d.name destination_name,
            d.country,
            d.timezone,
            -- the departure end of the first flight segment
            f.departure_time_zone,
            f.departure_airport_code,
            -- assigned: the item belongs to this viewer. On a group trip they must be a named participant;
            -- on a solo trip an item with nobody named belongs to the one traveller.
            (EXISTS (SELECT 1 FROM itinerary_item_participants p
                      WHERE p.itinerary_item_id = i.id AND p.trip_member_id = viewer.id)
              OR (t.trip_type = 'SOLO'
                  AND NOT EXISTS (SELECT 1 FROM itinerary_item_participants p
                                   WHERE p.itinerary_item_id = i.id))) assigned,
            -- assigned_any: somebody, not necessarily the viewer, is named on the item
            EXISTS (SELECT 1 FROM itinerary_item_participants p WHERE p.itinerary_item_id = i.id) assigned_any
        FROM trip t
        JOIN trip_members viewer ON viewer.trip_id = t.id AND viewer.user_id = ?
        LEFT JOIN explore_personal_hours h ON h.trip_id = t.id AND h.user_id = viewer.user_id
        LEFT JOIN itineraries it ON it.trip_id = t.id
        LEFT JOIN itinerary_items i ON i.itinerary_id = it.id
        LEFT JOIN reservations r ON r.id = i.reservation_id
        LEFT JOIN activity_endpoint_history u ON u.id = r.endpoint_update_id
        LEFT JOIN travel_document_extractions e ON e.id = r.confirmed_extraction_id
        LEFT JOIN activities a ON a.id = i.activity_id
        LEFT JOIN destinations d ON d.id = a.destination_id
        LEFT JOIN LATERAL (SELECT departure_time_zone, departure_airport_code FROM flight_segments
                           WHERE reservation_id = r.id AND r.type = 'FLIGHT' ORDER BY segment_order LIMIT 1) f ON true
        WHERE t.id = ?
        ORDER BY i.id
        """;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<Scheduled> read(Long tripId, Long userId) {
        return snapshot(tripId, userId).assigned();
    }

    /** Runs outside any transaction so the final re-read sees the latest saved data, not an older repeatable-read picture. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SourceSnapshot snapshot(Long tripId, Long userId) {
        List<Row> rows = jdbc.query(SQL, (row, index) -> toRow(row), userId, tripId);
        if (rows.isEmpty()) {
            // A non-member and a missing trip get the same answer, so the reply never reveals whether a trip exists.
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, NOT_A_MEMBER);
        }
        Row first = rows.getFirst();
        return new SourceSnapshot(first.tripStart(), first.tripEnd(),
                rows.stream().map(Row::scheduled).filter(Objects::nonNull).toList(),
                rows.stream().map(Row::unassigned).filter(Objects::nonNull).toList(),
                first.explorationHours(), first.hoursVersion());
    }

    /** Every item on the trip that is not cancelled, whoever it is for. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<Scheduled> readTrip(Long tripId, Long userId) {
        return jdbc.query(SQL, (row, index) -> {
            Long id = row.getObject("id", Long.class);
            if (id == null || is(row, "reservation_status", ReservationStatus.CANCELLED)) return null;
            return toBusyBlock(row, id, row.getObject("start_date_time", LocalDateTime.class),
                    row.getObject("end_date_time", LocalDateTime.class), isFixedTime(row));
        }, userId, tripId).stream().filter(Objects::nonNull).toList();
    }

    private static Row toRow(ResultSet row) throws SQLException {
        Scheduled scheduled = null;
        Unassigned unassigned = null;
        Long id = row.getObject("id", Long.class);
        if (id != null && !is(row, "reservation_status", ReservationStatus.CANCELLED)) {
            LocalDateTime start = row.getObject("start_date_time", LocalDateTime.class);
            LocalDateTime end = row.getObject("end_date_time", LocalDateTime.class);
            boolean fixedTime = isFixedTime(row);
            if (row.getBoolean("assigned")) {
                scheduled = toBusyBlock(row, id, start, end, fixedTime);
            } else if (fixedTime && !row.getBoolean("assigned_any")) {
                unassigned = new Unassigned(id, start, end);
            }
        }
        return new Row(row.getObject("start_date", LocalDate.class), row.getObject("end_date", LocalDate.class),
                row.getString("exploration_hours"), row.getLong("hours_version"), scheduled, unassigned);
    }

    private static boolean isFixedTime(ResultSet row) throws SQLException {
        return !is(row, "flexibility", ItineraryItemFlexibility.FLEXIBLE)
                || is(row, "reservation_status", ReservationStatus.CONFIRMED);
    }

    static Scheduled toBusyBlock(ResultSet row, Long id, LocalDateTime start, LocalDateTime end,
                                         boolean fixedTime) throws SQLException {
        boolean flight = is(row, "reservation_type", ReservationType.FLIGHT);
        Long reservationId = row.getObject("reservation_id", Long.class);
        Zone zone = timeZone(row, flight, reservationId);
        BookingLocation location = bookingLocation(row, reservationId);
        ConfirmedArrivalEvidence.Source arrivalSource = arrivalSource(row);
        var arrival = arrivalSource == null
                ? new ConfirmedArrivalEvidence.Evidence(null, null) : arrivalSource.resolve(start, zone.id());
        // A flight has no end here: its listed end is the landing, in another place and time zone.
        LocalDateTime busyUntil = flight ? null : end;
        String endZone = flight ? null : zone.id();
        String zoneSource = zone.source() == null ? null : zone.source().name();
        return new Scheduled(id, row.getString("title"), start, zone.id(), zoneSource, location.coordinates(),
                placeName(row, flight, reservationId), location.address(), locality(row), flight, busyUntil, endZone,
                reservationId, arrival.leadMinutes(), fixedTime, arrival.issue(), arrivalSource,
                endingEvidence(row, reservationId), savedPlaceId(row));
    }

    private static String placeName(ResultSet row, boolean flight, Long reservationId) throws SQLException {
        if (reservationId == null) {
            String activityName = row.getString("activity_name");
            return activityName != null ? activityName : row.getString("title");
        }
        String airportCode = row.getString("departure_airport_code");
        if (flight && airportCode != null) return airportCode + " airport";
        String meetingPointName = row.getString("location_name");
        return isBlank(meetingPointName) ? row.getString("reservation_name") : meetingPointName;
    }

    private static BookingLocation bookingLocation(ResultSet row, Long reservationId) throws SQLException {
        if (reservationId == null) return new BookingLocation(null, null);
        String checkedAddress = row.getString("location_address");
        String address = isBlank(checkedAddress) ? row.getString("location") : checkedAddress;
        Coordinates point = coordinates(row.getBigDecimal("location_latitude"),
                row.getBigDecimal("location_longitude"));
        return new BookingLocation(address, point);
    }

    /** Booking zone first, then the zone saved on the item, and only then the destination's. */
    private static Zone timeZone(ResultSet row, boolean flight, Long reservationId) throws SQLException {
        if (reservationId != null && flight && row.getString("departure_airport_code") != null) {
            return new Zone(row.getString("departure_time_zone"), TimeZoneSource.FLIGHT_SEGMENT);
        }
        if (reservationId != null && !flight && row.getString("schedule_time_zone") != null) {
            return new Zone(row.getString("schedule_time_zone"), TimeZoneSource.RESERVATION);
        }
        if (row.getString("item_time_zone") != null) {
            return new Zone(row.getString("item_time_zone"), TimeZoneSource.ITEM);
        }
        TimeZoneSource fallback = row.getString("destination_name") == null ? null : TimeZoneSource.DESTINATION;
        return new Zone(row.getString("timezone"), fallback);
    }

    private static String locality(ResultSet row) throws SQLException {
        String destination = row.getString("destination_name");
        return destination == null ? null : destination + ", " + row.getString("country");
    }

    private static ConfirmedArrivalEvidence.Source arrivalSource(ResultSet row) throws SQLException {
        if (!is(row, "reservation_type", ReservationType.ACTIVITY)) return null;
        OffsetDateTime reviewed = row.getObject("required_arrival_at", OffsetDateTime.class);
        return new ConfirmedArrivalEvidence.Source(row.getString("confirmed_booking_data"),
                row.getObject("confirmed_booking_index", Integer.class),
                reviewed == null ? null : reviewed.toInstant());
    }

    private static String savedPlaceId(ResultSet row) throws SQLException {
        String added = row.getString("activity_place_id");
        return isBlank(added) ? row.getString("meeting_place_id") : added;
    }

    private static EndingEvidence endingEvidence(ResultSet row, Long reservationId) throws SQLException {
        String addedPlaceId = row.getString("activity_place_id");
        // An activity added from Explore ends at the place it was added with; only its ID is kept.
        if (reservationId == null && !isBlank(addedPlaceId))
            return new EndingEvidence(null, null, row.getString("activity_name"), null, addedPlaceId, 0, true);
        boolean reviewed = row.getObject("ending_location_reviewed_at") != null;
        boolean unknown = ENDING_SOURCE_UNKNOWN.equals(row.getString("ending_location_source"));
        Coordinates point = coordinates(row.getBigDecimal("ending_location_latitude"),
                row.getBigDecimal("ending_location_longitude"));
        return new EndingEvidence(reservationId, point,
                row.getString("ending_location_name"), row.getString("ending_location_address"),
                row.getString("ending_place_id"), row.getLong("ending_location_version"), reviewed && !unknown);
    }

    private static Coordinates coordinates(BigDecimal latitude, BigDecimal longitude) {
        if (latitude == null || longitude == null) return null;
        return new Coordinates(latitude.doubleValue(), longitude.doubleValue());
    }

    private static boolean is(ResultSet row, String column, Enum<?> value) throws SQLException {
        return value.name().equals(row.getString(column));
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
