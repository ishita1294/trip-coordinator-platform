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

/**
 * Reads one trip's itinerary, as one traveller is allowed to see it, in a single database query. It exists so that
 * everything the Explore feature knows about the schedule comes from one consistent, authorised snapshot: it builds
 * plain records, never database entities, and never keeps any place content from a map provider.
 */
@Service
public class CommitmentReader {
    /** Where the time zone of an item came from; its name is what the records carry. */
    enum TimeZoneSource { DESTINATION, RESERVATION, FLIGHT_SEGMENT, ITEM }

    /** Where a tour or activity is known to end, for planning what to do after it. */
    public record EndingEvidence(Long reservationId, Coordinates coordinates, String name, String address,
                                 String placeId, long version, boolean confirmed) {}

    /**
     * One item the traveller is committed to. The field names and order are part of the schedule revision fingerprint
     * (built from this record's text form), so they must not be renamed or reordered.
     */
    public record Scheduled(Long id, String title, LocalDateTime start, String timeZone, String zoneSource,
                            Coordinates coordinates, String placeName, String address, String locality,
                            boolean flight, LocalDateTime end, String endTimeZone, Long reservationId,
                            Integer documentedArrivalLeadMinutes, boolean hard, String arrivalRequirementIssue,
                            ConfirmedArrivalEvidence.Source arrivalSource, EndingEvidence endingEvidence) {
        /** The same item with its arrival lead and any arrival problem worked out again for the given time zone. */
        public Scheduled withArrivalZone(String zone) {
            if (arrivalSource == null) return this;
            var evidence = arrivalSource.resolve(start, zone);
            return new Scheduled(id, title, start, timeZone, zoneSource, coordinates, placeName, address, locality,
                    flight, end, endTimeZone, reservationId, evidence.leadMinutes(), hard, evidence.issue(),
                    arrivalSource, endingEvidence);
        }
    }

    /** A fixed-time item on a group trip that nobody has been assigned to yet. */
    public record Unassigned(Long id, LocalDateTime start, LocalDateTime end) {}

    /** Everything read for one traveller on one trip. */
    public record SourceSnapshot(LocalDate tripStart, LocalDate tripEnd, List<Scheduled> assigned,
                                 List<Unassigned> unassigned, String explorationHours, long hoursVersion) {}

    /** One result row turned into plain values: the trip-level facts, plus at most one of the two item kinds. */
    private record Row(LocalDate tripStart, LocalDate tripEnd, String explorationHours, long hoursVersion,
                       Scheduled scheduled, Unassigned unassigned) {}

    /** A booking's address and map point. */
    private record BookingLocation(String address, Coordinates coordinates) {}

    /** A time zone together with where we learned it. */
    private record Zone(String id, TimeZoneSource source) {}

    private static final String ENDING_SOURCE_UNKNOWN = "UNKNOWN";
    private static final String NOT_A_MEMBER = "Traveler must belong to this trip";

    private final JdbcTemplate jdbc;

    public CommitmentReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One row per itinerary item (or a single row when the trip has none). Only the first flight segment of a booking
     * is joined, picked by LATERAL in segment order. The assigned flags use EXISTS so that an item with several
     * participants is not repeated; who may see the trip is decided by the join on the viewer's own membership.
     */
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

    /** Only the items that belong to the traveller; see {@link #snapshot}. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<Scheduled> read(Long tripId, Long userId) {
        return snapshot(tripId, userId).assigned();
    }

    /**
     * The trip's dates, the traveller's exploring hours, their own items and the unclaimed fixed items.
     *
     * <p>It deliberately runs outside any surrounding transaction. Explore reads the schedule again at the end of a
     * long preview to check that nobody edited it meanwhile. If that second read joined a caller's transaction that
     * was already open at repeatable-read isolation, it would be served the older picture and miss the edit. Run on
     * its own, every call sees the latest saved data; the single statement is already consistent by itself.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SourceSnapshot snapshot(Long tripId, Long userId) {
        List<Row> rows = jdbc.query(SQL, (row, index) -> toRow(row), userId, tripId);
        if (rows.isEmpty()) {
            // No row means the traveller is not on the trip, or the trip does not exist. Both get the same answer, so
            // the reply never reveals whether a trip exists to someone who is not a member of it.
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, NOT_A_MEMBER);
        }
        Row first = rows.getFirst();
        return new SourceSnapshot(first.tripStart(), first.tripEnd(),
                rows.stream().map(Row::scheduled).filter(Objects::nonNull).toList(),
                rows.stream().map(Row::unassigned).filter(Objects::nonNull).toList(),
                first.explorationHours(), first.hoursVersion());
    }

    /**
     * Turns one result row into plain values. An item that is the traveller's becomes a {@link Scheduled}; a fixed item
     * that nobody at all is assigned to becomes an {@link Unassigned}. Cancelled bookings, flexible unclaimed items and
     * items that belong to somebody else yield nothing.
     */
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

    /** True when the item's time should be treated as fixed: it is not marked flexible, or its booking is confirmed. */
    private static boolean isFixedTime(ResultSet row) throws SQLException {
        return !is(row, "flexibility", ItineraryItemFlexibility.FLEXIBLE)
                || is(row, "reservation_status", ReservationStatus.CONFIRMED);
    }

    /** One item of the traveller's day, with where and in which time zone it happens. */
    private static Scheduled toBusyBlock(ResultSet row, Long id, LocalDateTime start, LocalDateTime end,
                                         boolean fixedTime) throws SQLException {
        boolean flight = is(row, "reservation_type", ReservationType.FLIGHT);
        Long reservationId = row.getObject("reservation_id", Long.class);
        Zone zone = timeZone(row, flight, reservationId);
        BookingLocation location = bookingLocation(row, reservationId);
        ConfirmedArrivalEvidence.Source arrivalSource = arrivalSource(row);
        var arrival = arrivalSource == null
                ? new ConfirmedArrivalEvidence.Evidence(null, null) : arrivalSource.resolve(start, zone.id());
        // A flight has no end here: its listed end is the landing, which is in another place and time zone, and nothing
        // in this query says which. The flight counts only as the moment of leaving from the departure airport.
        LocalDateTime busyUntil = flight ? null : end;
        String endZone = flight ? null : zone.id();
        String zoneSource = zone.source() == null ? null : zone.source().name();
        return new Scheduled(id, row.getString("title"), start, zone.id(), zoneSource, location.coordinates(),
                placeName(row, flight, reservationId), location.address(), locality(row), flight, busyUntil, endZone,
                reservationId, arrival.leadMinutes(), fixedTime, arrival.issue(), arrivalSource,
                endingEvidence(row, reservationId));
    }

    /**
     * The name to show for the place: an airport for a flight, else the booking's meeting-point name, else the
     * booking's name. An item with no booking is named after its activity, or after its own title.
     */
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

    /** The booking's address (the checked one wins over the older one) and map point; empty with no booking. */
    private static BookingLocation bookingLocation(ResultSet row, Long reservationId) throws SQLException {
        if (reservationId == null) return new BookingLocation(null, null);
        String checkedAddress = row.getString("location_address");
        String address = isBlank(checkedAddress) ? row.getString("location") : checkedAddress;
        Coordinates point = coordinates(row.getBigDecimal("location_latitude"),
                row.getBigDecimal("location_longitude"));
        return new BookingLocation(address, point);
    }

    /**
     * The time zone of the item and where it came from. A flight uses the zone of its departure airport and any other
     * booking uses its own zone. When the booking gives none, the zone saved on the item itself applies, and only after
     * that the destination's zone.
     */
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

    /** "Rome, Italy" for an item tied to a destination; nothing otherwise. */
    private static String locality(ResultSet row) throws SQLException {
        String destination = row.getString("destination_name");
        return destination == null ? null : destination + ", " + row.getString("country");
    }

    /** Where an activity booking's arrival rule can be read from; only activities have such a rule. */
    private static ConfirmedArrivalEvidence.Source arrivalSource(ResultSet row) throws SQLException {
        if (!is(row, "reservation_type", ReservationType.ACTIVITY)) return null;
        OffsetDateTime reviewed = row.getObject("required_arrival_at", OffsetDateTime.class);
        return new ConfirmedArrivalEvidence.Source(row.getString("confirmed_booking_data"),
                row.getObject("confirmed_booking_index", Integer.class),
                reviewed == null ? null : reviewed.toInstant());
    }

    /** Where the activity ends. It counts as confirmed once someone reviewed it, unless they answered unknown. */
    private static EndingEvidence endingEvidence(ResultSet row, Long reservationId) throws SQLException {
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

    /** True when the text column holds exactly the name of the given enum value. */
    private static boolean is(ResultSet row, String column, Enum<?> value) throws SQLException {
        return value.name().equals(row.getString(column));
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
