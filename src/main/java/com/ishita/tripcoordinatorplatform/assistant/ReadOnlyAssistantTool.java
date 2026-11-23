package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;

/**
 * Defines the supported read-only tool requests and results. Requests contain no user identity;
 * execution uses the signed-in user.
 */
public final class ReadOnlyAssistantTool {
    private ReadOnlyAssistantTool() {}
    public sealed interface Call permits DiscoverBookings,ReadBooking,DiscoverTrips {}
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
    public sealed interface Result permits Discovery,Information,Failure,Trips {}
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
    public enum Error { INVALID_ARGUMENT, NOT_FOUND, FORBIDDEN, CONFLICT, UNAVAILABLE }
    public record Failure(Error code,String message) implements Result {}
}
