package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Defines the supported read-only tool requests and results. Requests contain no user identity;
 * execution uses the signed-in user.
 */
public final class ReadOnlyAssistantTool {
    private ReadOnlyAssistantTool() {}
    public static final int MAX_WINDOW_ID_LENGTH = 200;
    public sealed interface Call permits DiscoverBookings,ReadBooking,DiscoverTrips,ExploreSearch {}
    // The traveller and trip are never arguments: the server uses the signed-in user and the conversation's own trip.
    public record ExploreSearch(String windowId) implements Call {
        public ExploreSearch {
            if (windowId != null && (windowId.isBlank() || windowId.length() > MAX_WINDOW_ID_LENGTH))
                throw new IllegalArgumentException("Invalid free-time window ID");
        }
    }
    public record DiscoverTrips(com.ishita.tripcoordinatorplatform.service.TripDiscoveryService.Criteria criteria) implements Call {}
    public enum BookingScope { TRIP, ALL_ACCESSIBLE_TRIPS }
    public record DiscoverBookings(BookingDiscoveryCriteria criteria,Long tripId,BookingScope scope,BookingDaySearch daySearch,
            boolean includeDetails) implements Call {
        public DiscoverBookings { scope=scope==null?BookingScope.TRIP:scope; }
        public DiscoverBookings(BookingDiscoveryCriteria criteria,Long tripId,BookingScope scope,
                BookingDaySearch daySearch){this(criteria,tripId,scope,daySearch,false);}
        public DiscoverBookings(BookingDiscoveryCriteria criteria,Long tripId,BookingScope scope){this(criteria,tripId,scope,null);}
        public DiscoverBookings(BookingDiscoveryCriteria criteria,Long tripId){this(criteria,tripId,BookingScope.TRIP);}
        public DiscoverBookings(BookingDiscoveryCriteria criteria){this(criteria,null);}
    }
    public record ReadBooking(Long reservationId,Long tripId) implements Call {
        public ReadBooking(Long reservationId){this(reservationId,null);}
    }
    public sealed interface Result permits Discovery,Information,Failure,Trips,ExploreOutcome {}
    public enum ExploreStatus { CHOOSE_WINDOW, FOUND, NOTHING_FITS }
    public record ExploreWindow(String id, LocalDate date, String timeZone, LocalDateTime localStart, LocalDateTime localEnd,
            Long minutes) {}
    /** What the model sees of one place: its ID and facts about the visit, never a name, address or route. */
    public record ExplorePlace(String placeId, String whyItFits, VisitFeasibility.Status status, Long travelMinutes,
            Instant visitStartsAt, Instant visitEndsAt, Instant opensAt, Instant closesAt, boolean usualHours) {}
    public record ExploreAttribution(String name, String uri) {}
    /** Google content for one place. Never stored and never sent to the model; the screen shows it for the live reply only. */
    public record ExploreCard(String placeId, String name, String address, String mapsUri, VisitFeasibility.Status status,
            Long travelMinutes, Instant visitStartsAt, Instant visitEndsAt, Instant opensAt, Instant closesAt, boolean usualHours,
            List<ExploreAttribution> attributions) {}
    public record ExploreOutcome(ExploreStatus status, List<ExploreWindow> windows, List<ExplorePlace> places,
            List<String> warnings, @com.fasterxml.jackson.annotation.JsonIgnore List<ExploreCard> cards) implements Result {
        public ExploreOutcome {
            windows = windows == null ? List.of() : List.copyOf(windows);
            places = places == null ? List.of() : List.copyOf(places);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
            cards = cards == null ? List.of() : List.copyOf(cards);
        }
    }
    public record Trips(com.ishita.tripcoordinatorplatform.service.TripDiscoveryService.Result value) implements Result {}
    public record BookingDetail(Long reservationId,Long tripId,BookingInformation information,Failure failure) {
        public BookingDetail {if((information==null)==(failure==null))throw new IllegalArgumentException("A detail read must contain " +
                "information or an explicit failure");}
    }
    public record Discovery(BookingDiscoveryResult value,Long tripId,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                    java.util.List<BookingDetail> details) implements Result {
        public Discovery {details=details==null?java.util.List.of():java.util.List.copyOf(details);}
        public Discovery(BookingDiscoveryResult value,Long tripId){this(value,tripId,java.util.List.of());}
        public Discovery(BookingDiscoveryResult value){this(value,null);}
    }
    public record Information(BookingInformation value,Long tripId) implements Result {
        public Information(BookingInformation value){this(value,null);}
    }
    public enum Error { INVALID_ARGUMENT, NOT_FOUND, FORBIDDEN, CONFLICT, UNAVAILABLE, NO_FREE_TIME, NO_START_POINT, LIMIT_REACHED }
    public record Failure(Error code,String message) implements Result {}
}
