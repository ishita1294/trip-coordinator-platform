package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import java.time.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.domain.*;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.util.*;
import static com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult.*;

/**
 * Finds saved reservations within one trip or across current trip memberships. It never searches source documents or chooses among multiple
 * matches.
 */
@Service
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
public class BookingDiscoveryService {
    public static final int MAX_PAGE_SIZE=100;
    private final ReservationRepository reservations;
    private final TripAccessService access;
    private final BookingInformationService information;
    public BookingDiscoveryService(ReservationRepository reservations,TripAccessService access,BookingInformationService information){
        this.reservations=reservations;this.access=access;this.information=information;
    }

    @Transactional(readOnly=true)
    public BookingDiscoveryResult search(Long tripId,BookingDiscoveryCriteria criteria,Long actorId){
        access.requireMembership(tripId,actorId);
        var rejected=validate(criteria);
        if(rejected!=null)return rejected;
        boolean tripWide=criteria.mode()==BookingDiscoveryCriteria.Mode.TRIP_WIDE;
        Long id=searchId(criteria);
        var eligible=reservations.findByTrip_Id(tripId).stream()
                // Keep this check even though the repository query is trip-scoped.
                .filter(r->r.getTrip()!=null && Objects.equals(r.getTrip().getId(),tripId))
                .filter(r->id==null || id.equals(r.getId()))
                .filter(r->text(criteria.bookingReference())==null
                        || text(criteria.bookingReference()).equals(text(r.getConfirmationNumber())))
                .filter(r->contains(r.getProvider(),criteria.provider()))
                .filter(r->criteria.type()==null || criteria.type()==r.getType())
                .filter(r->matchesDates(r,criteria))
                .sorted(Comparator.comparing(Reservation::getId)).toList();
        var matches=eligible.stream().filter(r->contains(r.getName(),criteria.name())).toList();
        boolean fallback=matches.isEmpty() && !nameTokens(criteria.name()).isEmpty();
        if(fallback)matches=eligible.stream().filter(r->matchesNameTokens(r.getName(),criteria.name())).toList();
        if(matches.isEmpty())return matching(new BookingDiscoveryResult(Status.NO_MATCH,null,List.of(),false,
                "No accessible saved booking matches these criteria.",criteria.page(),criteria.pageSize(),0,0),fallback);
        Status status=matches.size()==1?Status.UNIQUE:Status.AMBIGUOUS;
        long offset=(long)criteria.page()*criteria.pageSize();
        var candidates=matches.stream().skip(offset).limit(criteria.pageSize()).map(r->new Candidate(r.getId(),r.getType(),r.getName(),
                r.getProvider(),
                r.getConfirmationNumber(),r.getStatus(),r.getStartDateTime(),r.getEndDateTime(),r.getScheduleTimeZone())).toList();
        return matching(new BookingDiscoveryResult(status,status==Status.UNIQUE?matches.getFirst().getId():null,candidates,
                offset+candidates.size()<matches.size(),status==Status.UNIQUE?"One saved booking matches.":tripWide?"Multiple saved " +
                        "bookings exist in this trip. Use pagination for listing or filters to identify a specific booking.":"Ask the " +
                        "traveler to identify a booking or provide narrower criteria.",
                criteria.page(),criteria.pageSize(),matches.size(),(matches.size()+(long)criteria.pageSize()-1)/criteria.pageSize()),
                        fallback);
    }

    @Transactional(readOnly=true)
    public BookingDiscoveryResult searchAccessible(BookingDiscoveryCriteria criteria,Long actorId){
        if(actorId==null || actorId<=0)throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var rejected=validate(criteria);
        if(rejected!=null)return rejected;
        var specification=authorizedSearch(criteria,actorId,null);
        var page=reservations.findAll(specification,org.springframework.data.domain.PageRequest.of(criteria.page(),criteria.pageSize(),
                org.springframework.data.domain.Sort.by("trip.id","id")));
        long total=page.getTotalElements();
        var candidates=page.getContent().stream().map(r->new Candidate(r.getId(),r.getType(),r.getName(),r.getProvider(),
                r.getConfirmationNumber(),r.getStatus(),r.getStartDateTime(),r.getEndDateTime(),r.getScheduleTimeZone(),
                r.getTrip().getId(),r.getTrip().getName())).toList();
        Status status=total==0?Status.NO_MATCH:total==1?Status.UNIQUE:Status.AMBIGUOUS;
        // A unique match is resolved only if it is on the requested page; no additional read is needed.
        Long resolved=total==1 && !candidates.isEmpty()?candidates.getFirst().reservationId():null;
        if(total==0 && !nameTokens(criteria.name()).isEmpty())return tokenSearch(criteria,actorId);
        return new BookingDiscoveryResult(status,resolved,candidates,page.hasNext(),
                "Searched all currently accessible trips. Pagination describes matching bookings, not unchecked trips.",
                criteria.page(),criteria.pageSize(),total,page.getTotalPages());
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public BookingDiscoveryResult searchDay(Long tripId,BookingDiscoveryCriteria criteria,Long actorId,BookingDaySearch day){
        if(actorId==null || actorId<=0)throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(tripId!=null)access.requireMembership(tripId,actorId);
        if(criteria==null || day==null)return empty(Status.INVALID_CRITERIA,"Supply a resolved day search and booking criteria.");
        try{day.requireResolved();
        }catch(RuntimeException invalid){return empty(Status.INVALID_CRITERIA,"A valid resolved local day and IANA timezone are required.");
        }
        String invalid=invalid(criteria);
        if(invalid!=null)return empty(Status.INVALID_CRITERIA,invalid);
        if(criteria.mode()!=BookingDiscoveryCriteria.Mode.FILTERED || criteria.date()!=null || criteria.fromDate()!=null
                || criteria.toDate()!=null || criteria.contextReservationId()!=null)
            return empty(Status.INVALID_CRITERIA,"Use FILTERED for daySearch; leave date, fromDate, toDate and contextReservationId null.");
        var literal=dayMatches(tripId,criteria,actorId,day,false);
        return literal.daySearch().totalCandidates()==0 && !nameTokens(criteria.name()).isEmpty()
                ?dayMatches(tripId,criteria,actorId,day,true):literal;
    }
    private BookingDiscoveryResult dayMatches(Long tripId,BookingDiscoveryCriteria criteria,Long actorId,BookingDaySearch day,
            boolean fallback){
        var specification=authorizedSearch(criteria,actorId,tripId,fallback);
        var candidates=new ArrayList<Candidate>();
        long matches=0,uncertain=0,seen=0,offset=(long)criteria.page()*criteria.pageSize();
        Long uniqueId=null,lastTrip=null,lastId=null;
        while(true){
            Long afterTrip=lastTrip,afterId=lastId;
            Specification<Reservation> remaining=specification;
            if(afterId!=null)remaining=remaining.and((root,query,cb)->cb.or(
                    cb.greaterThan(root.get("trip").get("id"),afterTrip),
                    cb.and(cb.equal(root.get("trip").get("id"),afterTrip),cb.greaterThan(root.get("id"),afterId))));
            var batch=reservations.findBy(remaining,q->q.slice(PageRequest.of(0,200,Sort.by("trip.id","id"))));
            for(var booking:batch){
                lastTrip=booking.getTrip().getId();lastId=booking.getId();
                if(fallback && !matchesNameTokens(booking.getName(),criteria.name()))continue;
                var comparison=compareDay(booking,day);
                if(comparison.match()==null)continue;
                if(comparison.match()==DayMatch.MATCH){matches++;uniqueId=booking.getId();}else uncertain++;
                if(seen>=offset && candidates.size()<criteria.pageSize())candidates.add(new Candidate(booking.getId(),booking.getType(),
                        booking.getName(),booking.getProvider(),booking.getConfirmationNumber(),booking.getStatus(),
                        booking.getStartDateTime(),booking.getEndDateTime(),booking.getScheduleTimeZone(),
                        booking.getTrip().getId(),booking.getTrip().getName(),comparison.match(),comparison.uncertainty()));
                seen++;
            }
            if(!batch.hasNext())break;
        }
        Status status=uncertain>0 || matches>1?Status.AMBIGUOUS:matches==1?Status.UNIQUE:Status.NO_MATCH;
        var coverage=new DayCoverage(day.date(),day.timeZone(),day.start(),day.end(),uncertain==0,uncertain,seen);
        return matching(new BookingDiscoveryResult(status,status==Status.UNIQUE?uniqueId:null,candidates,
                offset+candidates.size()<seen,
                "totalMatches counts definite day matches. Pages include matches and uncertain candidates; coverageComplete is false " +
                        "when any schedule cannot be compared reliably.",
                criteria.page(),criteria.pageSize(),matches,(seen+criteria.pageSize()-1)/criteria.pageSize(),coverage),fallback);
    }

    private record DayComparison(DayMatch match,String uncertainty) {}
    private static DayComparison compareDay(Reservation booking,BookingDaySearch day){
        var start=booking.getStartDateTime();var end=booking.getEndDateTime();
        if(scheduleCannotOverlap(start,end,day))return new DayComparison(null,null);
        String zone=BookingDaySearch.validTimeZone(booking.getScheduleTimeZone());
        if(start==null || zone==null)return new DayComparison(DayMatch.UNDETERMINED,
                "Scheduled start or authoritative IANA timezone is missing or invalid.");
        if(booking.getType()==com.ishita.tripcoordinatorplatform.model.ReservationType.FLIGHT
                || booking.getType()==com.ishita.tripcoordinatorplatform.model.ReservationType.TRAIN)
            return new DayComparison(DayMatch.UNDETERMINED,"Separate departure and arrival timezone evidence is not established.");
        try {
            var rules=ZoneId.of(zone).getRules();var offsets=rules.getValidOffsets(start);
            if(offsets.size()!=1)return new DayComparison(DayMatch.UNDETERMINED,"Scheduled start falls in a DST gap or overlap.");
            var startAt=start.toInstant(offsets.getFirst());
            if(end==null){
                if(!startAt.isBefore(day.end()))return new DayComparison(null,null);
                if(!startAt.isBefore(day.start()))return new DayComparison(DayMatch.MATCH,
                        "End is not established; the scheduled start falls within the requested day.");
                return new DayComparison(DayMatch.UNDETERMINED,
                        "Start precedes the requested day; a missing end prevents ruling out an overlap.");
            }
            var endOffsets=rules.getValidOffsets(end);
            if(endOffsets.size()!=1)return new DayComparison(DayMatch.UNDETERMINED,"Scheduled end falls in a DST gap or overlap.");
            var endAt=end.toInstant(endOffsets.getFirst());
            if(!endAt.isAfter(startAt))return new DayComparison(DayMatch.UNDETERMINED,
                    "Scheduled end does not follow start; no overnight date is inferred.");
            return new DayComparison(startAt.isBefore(day.end()) && endAt.isAfter(day.start())?DayMatch.MATCH:null,null);
        }catch(DateTimeException invalid){return new DayComparison(DayMatch.UNDETERMINED,"Scheduled interval cannot be resolved.");}
    }

    private static boolean scheduleCannotOverlap(LocalDateTime start,LocalDateTime end,BookingDaySearch day){
        // Contradictory local endpoints need the existing interpretation checks, not an inferred repair.
        if(start==null || (end!=null && !end.isAfter(start)))return false;
        // These bounds cover every supported UTC offset, independently for each endpoint.
        // They can rule out overlap without choosing a missing timezone, including for travel.
        var earliestStart=start.toInstant(ZoneOffset.MAX);
        if(!earliestStart.isBefore(day.end()))return true;
        // A missing end never proves that an earlier-started booking has finished.
        return end!=null && !end.toInstant(ZoneOffset.MIN).isAfter(day.start());
    }

    private static Specification<Reservation> authorizedSearch(BookingDiscoveryCriteria criteria,Long actorId,Long tripId){
        return authorizedSearch(criteria,actorId,tripId,false);
    }
    private static Specification<Reservation> authorizedSearch(BookingDiscoveryCriteria criteria,Long actorId,Long tripId,boolean omitName){
        Long id=searchId(criteria);
        return (root,query,cb)->{
            var membership=query.subquery(Long.class);
            var member=membership.from(com.ishita.tripcoordinatorplatform.model.TripMember.class);
            membership.select(member.get("trip").get("id")).where(
                    cb.equal(member.get("user").get("id"),actorId),
                    cb.equal(member.get("trip").get("id"),root.get("trip").get("id")));
            var predicates=new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.exists(membership));
            if(tripId!=null)predicates.add(cb.equal(root.get("trip").get("id"),tripId));
            if(id!=null)predicates.add(cb.equal(root.get("id"),id));
            if(text(criteria.bookingReference())!=null)predicates.add(cb.equal(cb.lower(cb.trim(root.get("confirmationNumber"))),
                    text(criteria.bookingReference())));
            if(!omitName && text(criteria.name())!=null)predicates.add(cb.gt(cb.locate(cb.lower(cb.trim(root.get("name"))),
                    text(criteria.name())),0));
            if(text(criteria.provider())!=null)predicates.add(cb.gt(cb.locate(cb.lower(cb.trim(root.get("provider"))),
                    text(criteria.provider())),0));
            if(criteria.type()!=null)predicates.add(cb.equal(root.get("type"),criteria.type()));
            LocalDate from=criteria.date()!=null?criteria.date():criteria.fromDate(),to=criteria.date()!=null?criteria.date()
                    :criteria.toDate();
            if(from!=null || to!=null){
                predicates.add(cb.isNotNull(root.get("startDateTime")));
                if(from!=null)predicates.add(cb.or(cb.greaterThanOrEqualTo(root.get("startDateTime"),from.atStartOfDay()),
                        cb.greaterThanOrEqualTo(root.get("endDateTime"),from.atStartOfDay())));
                if(to!=null && !to.equals(LocalDate.MAX))predicates.add(cb.or(cb.lessThan(root.get("startDateTime"),
                        to.plusDays(1).atStartOfDay()),
                        cb.lessThan(root.get("endDateTime"),to.plusDays(1).atStartOfDay())));
            }
            // Fetch names with the page, without changing the separate full-set count query.
            if(query.getResultType()!=Long.class && query.getResultType()!=long.class)root.fetch("trip");
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
    }

    /** Only an empty full literal result permits token fallback; page emptiness alone never does. */
    private BookingDiscoveryResult tokenSearch(BookingDiscoveryCriteria criteria,Long actorId){
        var specification=authorizedSearch(criteria,actorId,null,true);
        var candidates=new ArrayList<Candidate>();long total=0,offset=(long)criteria.page()*criteria.pageSize();
        Long lastTrip=null,lastId=null,unique=null;
        while(true){
            Long afterTrip=lastTrip,afterId=lastId;
            Specification<Reservation> remaining=specification;
            if(afterId!=null)remaining=remaining.and((root,query,cb)->cb.or(cb.greaterThan(root.get("trip").get("id"),afterTrip),
                    cb.and(cb.equal(root.get("trip").get("id"),afterTrip),cb.greaterThan(root.get("id"),afterId))));
            var batch=reservations.findBy(remaining,q->q.slice(PageRequest.of(0,200,Sort.by("trip.id","id"))));
            for(var booking:batch){
                lastTrip=booking.getTrip().getId();lastId=booking.getId();
                if(!matchesNameTokens(booking.getName(),criteria.name()))continue;
                if(total>=offset && candidates.size()<criteria.pageSize())candidates.add(new Candidate(booking.getId(),booking.getType(),
                        booking.getName(),booking.getProvider(),booking.getConfirmationNumber(),booking.getStatus(),
                                booking.getStartDateTime(),
                        booking.getEndDateTime(),booking.getScheduleTimeZone(),booking.getTrip().getId(),booking.getTrip().getName()));
                total++;unique=booking.getId();
            }
            if(!batch.hasNext())break;
        }
        var status=total==0?Status.NO_MATCH:total==1?Status.UNIQUE:Status.AMBIGUOUS;
        return matching(new BookingDiscoveryResult(status,total==1 && !candidates.isEmpty()?unique:null,candidates,
                offset+candidates.size()<total,
                "Searched all currently accessible " +
                        "trips.",criteria.page(),criteria.pageSize(),total,(total+criteria.pageSize()-1)/criteria.pageSize()),true);
    }
    private static List<String> nameTokens(String value){
        if(value==null || value.isBlank())return List.of();
        var tokens=new ArrayList<String>();
        for(String token:value.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{M}\\p{N}]+"))if(!token.isEmpty())tokens.add(token);
        return tokens;
    }
    private static boolean matchesNameTokens(String name,String requested){
        var required=nameTokens(requested);if(required.isEmpty())return false;
        var available=new ArrayList<>(nameTokens(name));
        for(String token:required)if(!available.remove(token))return false;
        return true;
    }
    private static BookingDiscoveryResult matching(BookingDiscoveryResult result,boolean fallback){
        if(!fallback)return result;
        return new BookingDiscoveryResult(result.status(),result.resolvedReservationId(),result.candidates(),result.hasMoreCandidates(),
                result.explanation()+" Name fallback used case/whitespace/punctuation normalization and required every supplied whole " +
                        "token in any order; no other filters were relaxed.",
                result.page(),result.pageSize(),result.totalMatches(),result.totalPages(),result.daySearch(),
                        NameMatching.WHOLE_TOKEN_FALLBACK);
    }

    private static boolean explicit(BookingDiscoveryCriteria c){
        return c.reservationId()!=null || text(c.bookingReference())!=null || text(c.name())!=null
                || text(c.provider())!=null || c.type()!=null || c.date()!=null || c.fromDate()!=null || c.toDate()!=null;
    }
    private static Long searchId(BookingDiscoveryCriteria c){return explicit(c)?c.reservationId():c.contextReservationId();}
    private static BookingDiscoveryResult validate(BookingDiscoveryCriteria criteria){
        if(criteria==null)return empty(Status.INSUFFICIENT_CRITERIA,"Supply booking search criteria or a known booking context.");
        String invalid=invalid(criteria);
        if(invalid!=null)return empty(Status.INVALID_CRITERIA,invalid);
        boolean tripWide=criteria.mode()==BookingDiscoveryCriteria.Mode.TRIP_WIDE;
        if(tripWide && (explicit(criteria) || criteria.contextReservationId()!=null))
            return empty(Status.INVALID_CRITERIA,"TRIP_WIDE cannot be combined with filters or booking context; use FILTERED instead.");
        if(!tripWide && !explicit(criteria) && searchId(criteria)==null)
            return empty(Status.INSUFFICIENT_CRITERIA,
                    "Identify a booking using a reference, name, provider, type, date or reservation ID.");
        return null;
    }

    @Transactional(readOnly=true)
    public BookingInformation informationForUnique(Long tripId,BookingDiscoveryCriteria criteria,Long actorId){
        var result=search(tripId,criteria,actorId);
        if(result.status()!=Status.UNIQUE){
            HttpStatus status=switch(result.status()){
                case NO_MATCH -> HttpStatus.NOT_FOUND;
                case INVALID_CRITERIA,INSUFFICIENT_CRITERIA -> HttpStatus.BAD_REQUEST;
                default -> HttpStatus.CONFLICT;
            };
            throw new ResponseStatusException(status,result.explanation());
        }
        return information.read(tripId,result.resolvedReservationId(),actorId);
    }

    private static String invalid(BookingDiscoveryCriteria c){
        if(c.page()<0 || c.pageSize()<1 || c.pageSize()>MAX_PAGE_SIZE)
            return "Page must be zero or greater, and pageSize must be between 1 and 100.";
        if(c.reservationId()!=null && c.reservationId()<=0 || c.contextReservationId()!=null && c.contextReservationId()<=0)
            return "Reservation IDs must be positive.";
        for(String value:new String[]{c.bookingReference(),c.name(),c.provider()})
            if(value!=null && value.length()>255)return "Booking search text must contain at most 255 characters.";
        if(c.date()!=null && (c.fromDate()!=null || c.toDate()!=null))return "Use a date or a date range, not both.";
        if(c.fromDate()!=null && c.toDate()!=null && c.fromDate().isAfter(c.toDate()))return "The date range ends before it starts.";
        return null;
    }
    /** Inclusive calendar-date overlap using saved local dates; no timezone or instant is inferred. */
    private static boolean matchesDates(Reservation r,BookingDiscoveryCriteria c){
        LocalDate from=c.date()!=null?c.date():c.fromDate(),to=c.date()!=null?c.date():c.toDate();
        if(from==null && to==null)return true;
        if(r.getStartDateTime()==null)return false;
        LocalDate first=r.getStartDateTime().toLocalDate(),last=r.getEndDateTime()==null?first:r.getEndDateTime().toLocalDate();
        // Flight endpoints may use different local calendars. Search the displayed date span, not elapsed time.
        LocalDate lower=first.isBefore(last)?first:last,upper=first.isAfter(last)?first:last;
        return (from==null || !upper.isBefore(from)) && (to==null || !lower.isAfter(to));
    }
    private static boolean contains(String value,String query){return text(query)==null || text(value)!=null
            && text(value).contains(text(query));}
    private static String text(String value){return value==null || value.isBlank()?null:value.strip().toLowerCase(Locale.ROOT);}
    private static BookingDiscoveryResult empty(Status status,String explanation){
        return new BookingDiscoveryResult(status,null,List.of(),false,explanation,0,BookingDiscoveryCriteria.DEFAULT_PAGE_SIZE,0,0);
    }
}
