package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.model.ReservationType;
import java.time.*;

/** Describes a saved activity's schedule, never its validity or whether the traveler attended. */
public record BookingTemporalContext(Instant asOf, Phase phase, String reason) {
    public enum Phase { UPCOMING, ONGOING, PAST, UNDETERMINED }

    public static BookingTemporalContext derive(Instant asOf, ReservationType type,
            LocalDateTime start, LocalDateTime end, String timeZone) {
        if(type!=ReservationType.ACTIVITY)return unknown(asOf,"Activity schedule required");
        if(start==null || timeZone==null || timeZone.isBlank())return unknown(asOf,"Start or IANA timezone missing");
        try {
            if(!ZoneId.getAvailableZoneIds().contains(timeZone))return unknown(asOf,"IANA timezone unavailable");
            var zone=ZoneId.of(timeZone);
            var offsets=zone.getRules().getValidOffsets(start);
            if(offsets.size()!=1)return unknown(asOf,"Start falls in a DST gap or overlap");
            var startAt=start.toInstant(offsets.getFirst());
            Instant endAt=null;
            if(end!=null){
                var endOffsets=zone.getRules().getValidOffsets(end);
                if(endOffsets.size()!=1)return unknown(asOf,"End falls in a DST gap or overlap");
                endAt=end.toInstant(endOffsets.getFirst());
                if(!endAt.isAfter(startAt))return unknown(asOf,"End does not follow start");
            }
            if(asOf.isBefore(startAt))return new BookingTemporalContext(asOf,Phase.UPCOMING,null);
            if(endAt==null)return unknown(asOf,"Start has passed; end is not established");
            return new BookingTemporalContext(asOf,asOf.isBefore(endAt)?Phase.ONGOING:Phase.PAST,null);
        }catch(DateTimeException invalid){return unknown(asOf,"Schedule cannot be resolved");}
    }
    private static BookingTemporalContext unknown(Instant asOf,String reason){
        return new BookingTemporalContext(asOf,Phase.UNDETERMINED,reason);
    }
}
