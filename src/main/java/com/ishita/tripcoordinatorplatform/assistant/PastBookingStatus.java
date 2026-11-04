package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.model.ReservationStatus;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Keeps the "waiting for confirmation" style status of bookings that are already over out of the assistant's way.
 * <p>
 * Why it exists: once an activity has finished, whether it was ever confirmed no longer matters to the traveller, but the
 * assistant tends to mention it anyway. In lists of bookings the status is therefore left out and replaced by a
 * {@code statusNotShown} marker; in a booking's full details it stays (so a direct question can still be answered) but is
 * marked {@code statusOnlyIfAsked}. Cancelled bookings are never touched. This only changes what the model reads; the
 * saved data and the permission rechecks are not affected.
 */
public final class PastBookingStatus {
    private PastBookingStatus() {}

    /** True when a booking's status should stay quiet: its schedule is over and it was not cancelled. */
    public static boolean quiet(String phase,ReservationStatus status){
        return "PAST".equals(phase) && status!=ReservationStatus.CANCELLED;
    }

    /**
     * Walks a tool result and marks every booking whose id is in {@code pastIds} (bookings whose schedule phase is PAST).
     * A list row (it carries its own status) loses the status and gets {@code statusNotShown}; a detailed read (it carries
     * a "current" section) keeps its status and gets {@code statusOnlyIfAsked}.
     */
    public static void mark(JsonNode node,Set<Long> pastIds){
        if(pastIds.isEmpty() || node==null)return;
        if(node instanceof ObjectNode object){
            var id=object.get("reservationId");
            if(id!=null && id.canConvertToLong() && pastIds.contains(id.asLong()))markBooking(object);
            object.forEach(child->mark(child,pastIds));
        }else node.forEach(child->mark(child,pastIds));
    }

    private static void markBooking(ObjectNode booking){
        var status=booking.get("status");
        if(status!=null && status.isString() && !"CANCELLED".equals(status.asString())){
            booking.remove("status");booking.put("statusNotShown",true);
            return;
        }
        var current=booking.get("current");
        if(current!=null && current.isObject() && !"CANCELLED".equals(current.path("status").asString(""))){
            booking.put("statusOnlyIfAsked",true);
        }
    }

    /** The reservation ids whose schedule phase is PAST. */
    public static Set<Long> pastIds(Map<Long,BookingTemporalContext> timing){
        var ids=new java.util.HashSet<Long>();
        timing.forEach((id,context)->{if(context.phase()==BookingTemporalContext.Phase.PAST)ids.add(id);});
        return ids;
    }
}
