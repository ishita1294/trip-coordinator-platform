package com.ishita.tripcoordinatorplatform.assistant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.service.TripDiscoveryService;
import java.time.*;
import java.util.List;
import java.util.Objects;

/**
 * Compact, model-only view of one trip's saved bookings plus the accessible trips. It is built from the same
 * authorized discovery reads the tools use; the full results stay on the server for recheck and citations.
 */
public final class TripSummaryPreload {
    private TripSummaryPreload() {}
    public static final int MAX_BOOKINGS=40;
    public static final int MAX_TRIPS=20;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Booking(Long id,ReservationType type,String name,String provider,String reference,ReservationStatus status,
            LocalDateTime start,LocalDateTime end,String timeZone,String phase,Boolean statusNotShown) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Trip(Long id,String name,LocalDate start,LocalDate end) {}
    /** One destination the trip lists: its city name, country, arrival and departure dates and time zone (any may be missing). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Place(String city,String country,LocalDate arrival,LocalDate departure,String timeZone) {}
    /**
     * What the model is shown about one trip. tripName is the trip's own name (null if it is not in the trip list) so the
     * model can tell trips apart and name the right one. coversAllAccessibleBookings is true only when this one complete
     * trip is the user's only accessible trip.
     */
    public record View(Long tripId,String tripName,boolean complete,long totalBookings,boolean coversAllAccessibleBookings,
            long accessibleTrips,boolean tripsComplete,List<Booking> bookings,List<Trip> trips) {}

    public static View of(Instant asOf,Long tripId,BookingDiscoveryResult bookings,TripDiscoveryService.Result trips) {
        boolean complete=!bookings.hasMoreCandidates();
        var rows=bookings.candidates().stream().map(c->row(asOf,c)).toList();
        var tripRows=trips.candidates().stream().map(t->new Trip(t.tripId(),t.name(),t.startDate(),t.endDate())).toList();
        String name=tripRows.stream().filter(t->Objects.equals(t.id(),tripId)).map(Trip::name).findFirst().orElse(null);
        return new View(tripId,name,complete,bookings.totalMatches(),complete && trips.totalMatches()==1 && !trips.hasMore(),
                trips.totalMatches(),!trips.hasMore(),rows,tripRows);
    }
    /** Why this trip was summarised: the conversation is about it, it is open on screen, or the chat started from it. */
    public enum Basis { CONVERSATION_TRIP, OPEN_ON_SCREEN, STARTING_TRIP }
    /**
     * The sentence placed in front of the summary. It says plainly which trip this is and why it was chosen, that it is a
     * fresh authorized read, and that it covers no other trip unless coversAllAccessibleBookings is true. Why: the model
     * should use this trip as its default, not be told to doubt it.
     */
    public static String label(View view,Basis basis){
        String which=switch(basis){
            case CONVERSATION_TRIP->"the trip this conversation is about";
            case OPEN_ON_SCREEN->"the trip open on screen";
            case STARTING_TRIP->"the conversation's starting trip";
        };
        String name=view.tripName()==null?"":" \""+view.tripName()+"\"";
        return "Trip summary for "+which+name+" (tripId "+view.tripId()+"): a fresh authorized read of its bookings, rechecked before "
                +"your reply is saved. It is not a focus change and covers no other trip unless coversAllAccessibleBookings is true. "
                +"For a past booking the status is left out (statusNotShown) because it no longer matters; "
                +"look it up with a tool if the user asks about it";
    }
    /**
     * One summary row. For an activity that is already over, the confirmation/waiting status is left out: it no longer
     * matters to the traveller, and showing it makes the model mention it unprompted. Cancelled bookings keep their status
     * because that is still useful. The real status stays available to the model through its lookup tools.
     */
    private static Booking row(Instant asOf,BookingDiscoveryResult.Candidate c) {
        // Schedule phase is defined for activities only; asOf is stated once outside the rows.
        String phase=c.type()==ReservationType.ACTIVITY
                ?BookingTemporalContext.derive(asOf,c.type(),c.start(),c.end(),c.timeZone()).phase().name():null;
        boolean hide=PastBookingStatus.quiet(phase,c.status());
        return new Booking(c.reservationId(),c.type(),c.name(),c.provider(),c.bookingReference(),hide?null:c.status(),
                c.start(),c.end(),c.timeZone(),phase,hide?Boolean.TRUE:null);
    }
}
