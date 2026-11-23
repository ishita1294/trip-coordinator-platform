package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.ai.document.*;
import com.ishita.tripcoordinatorplatform.auth.*;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.*;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import com.ishita.tripcoordinatorplatform.request.TourCorrectionRequest.Change;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.*;
import static com.ishita.tripcoordinatorplatform.response.BookingInformation.*;

@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(
        type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
public class BookingInformationService {
    private final ReservationRepository reservations;
    private final BookingConfirmationReceiptRepository receipts;
    private final TravelDocumentExtractionRepository extractions;
    private final TourBookingStateService bookingState;
    private final TripAccessService trips;
    private final DocumentAccessService documents;
    private final JsonMapper mapper;

    public BookingInformationService(ReservationRepository reservations, BookingConfirmationReceiptRepository receipts,
            TravelDocumentExtractionRepository extractions, TourBookingStateService bookingState,
            TripAccessService trips, DocumentAccessService documents, JsonMapper mapper) {
        this.reservations=reservations; this.receipts=receipts; this.extractions=extractions;
        this.bookingState=bookingState; this.trips=trips; this.documents=documents; this.mapper=mapper;
    }

    @Transactional(readOnly=true)
    public BookingInformation read(Long tripId, Long reservationId, Long actorId) {
        trips.requireMembership(tripId,actorId);
        var reservation=reservations.findByIdAndTrip_Id(reservationId,tripId).orElse(null);
        var found=receipts.findAllByReservationId(reservationId);
        if(reservation==null && found.size()!=1)throw missing();
        if(found.size()>1)return result(reservationId,reservation,SourceStatus.INCONSISTENT,"Confirmation provenance is inconsistent.");
        var receipt=found.isEmpty()?null:found.getFirst();
        var extraction=reservation==null?null:reservation.getConfirmedExtraction();
        Integer index=reservation==null?null:reservation.getConfirmedBookingIndex();
        if(extraction==null && receipt!=null){
            extraction=extractions.findById(receipt.getExtractionId()).orElse(null);
            index=receipt.getOriginalBookingIndex();
        }
        if(extraction==null){
            if(reservation==null)throw missing();
            return result(reservationId,reservation,SourceStatus.UNAVAILABLE,
                    "No confirmed source association is available; no association was inferred.");
        }
        var document=extraction.getTravelDocument();
        if(document==null || !Objects.equals(document.getTrip().getId(),tripId)){
            if(reservation==null)throw missing();
            return result(reservationId,reservation,SourceStatus.INCONSISTENT,"Confirmation provenance is inconsistent.");
        }
        try { documents.require(tripId,document.getId(),false); }
        catch(ResponseStatusException denied){
            if(denied.getStatusCode().value()!=404 && denied.getStatusCode().value()!=403)throw denied;
            if(reservation==null)throw missing();
            return result(reservationId,reservation,SourceStatus.RESTRICTED,"Private source information is not available to this user.");
        }
        if(index==null || index<0 || receipt!=null && (!Objects.equals(receipt.getExtractionId(),extraction.getId())
                || receipt.getOriginalBookingIndex()!=index))
            return result(reservationId,reservation,SourceStatus.INCONSISTENT,"Confirmation provenance is inconsistent.");
        if(reservation!=null && reservation.getType()!=ReservationType.ACTIVITY)
            return result(reservationId,reservation,SourceStatus.UNSUPPORTED_CONTRACT,
                    "Semantic booking details currently support tours and attractions only.");
        try {
            var decoded=new TourExtractionCodec(mapper).decode(extraction.getExtractedData());
            var v3=decoded.reading();
            if(v3==null)return result(reservationId,reservation,SourceStatus.UNSUPPORTED_CONTRACT,
                    "This extraction remains readable through document review; this API requires V3 semantic facts.");
            if(index>=v3.bookings().size() || v3.bookings().get(index).bookingIndex()!=index)throw inconsistent();
            var hash=TourCorrectionService.hash(extraction.getExtractedData());
            if(receipt!=null && (!hash.equals(receipt.getExtractionSha256()) || receipt.getSchemaVersion()!=3
                    || !Objects.equals(receipt.getPromptVersion(),v3.provenance().promptVersion())))throw inconsistent();
            var accepted=acceptedReviews(document,extraction,index,reservation,receipt,v3);
            int bookingIndex=index;
            var applicable=new ArrayList<SupplementalReadingFact>();
            var notices=new ArrayList<SupplementalReadingFact>();
            var unresolved=new ArrayList<SupplementalReadingFact>();
            for(var fact:v3.supplementalFacts()){
                var scope=fact.applicability();
                if(scope.status()!=BookingFact.Status.CLEAR){
                    if(scope.alternatives().isEmpty()
                            || scope.alternatives().stream().anyMatch(s->couldApply(s,bookingIndex)))unresolved.add(fact);
                }else if(scope.value().kind()==SupplementalReadingFact.ScopeKind.DOCUMENT)notices.add(fact);
                else if(couldApply(scope.value(),index))applicable.add(fact);
            }
            var checks=new TourReadingValidator().validate(v3,v3.provenance().sourceSha256());
            var calculations=new EnumMap<BookingFact.Field,TourReadingValidator.Verification>(BookingFact.Field.class);
            checks.calculations().forEach((ref,value)->{if(ref.bookingIndex()==bookingIndex)calculations.put(ref.field(),value);});
            var confirmation=receipt==null?null:new Confirmation(receipt.getId(),receipt.getConfirmedBy(),receipt.getConfirmedAt(),
                    receipt.getReservationId(),receipt.getAcceptedReviewId(),receipt.getAcceptedReviewVersion());
            var details=new Details(document.getId(),extraction.getId(),index,3,hash,v3.provenance(),v3.bookings().get(index),
                    Map.copyOf(calculations),List.copyOf(applicable),List.copyOf(notices),List.copyOf(unresolved),
                    v3.supplementalCoverageWarning(),accepted,confirmation);
            return new BookingInformation(reservationId,reservation==null?Presence.RESERVATION_DELETED:Presence.SAVED,
                    current(reservation),new Source(SourceStatus.AVAILABLE,null,details));
        }catch(tools.jackson.core.JacksonException | IllegalArgumentException invalid){
            return result(reservationId,reservation,SourceStatus.INCONSISTENT,"Source information could not be safely composed.");
        }
    }

    private List<AcceptedReview> acceptedReviews(TravelDocument document,TravelDocumentExtraction extraction,int index,
            Reservation reservation,BookingConfirmationReceipt receipt,TourReading v3){
        Long lastId=receipt==null?reservation.getCorrectionReviewId():receipt.getAcceptedReviewId();
        var history=bookingState.accepted(document,extraction);
        var last=lastId==null?null:history.stream().filter(r->r.id.equals(lastId)).findFirst()
                .orElseThrow(BookingInformationService::inconsistent);
        if(last!=null && receipt!=null && !Objects.equals(receipt.getAcceptedReviewVersion(),last.version))throw inconsistent();
        Instant cutoff=receipt!=null?receipt.getConfirmedAt():last==null?Instant.MIN:last.acceptedAt;
        var result=new ArrayList<AcceptedReview>();
        for(var review:history){
            if(review.acceptedAt.isAfter(cutoff))continue;
            var changes=bookingState.changes(review).stream().filter(c->Objects.equals(c.bookingIndex(),index)).toList();
            if(changes.isEmpty())continue;
            if(lastId==null || !Objects.equals(review.actorId,document.getUploadedByUserId())
                    || !Objects.equals(review.acceptedBy,review.actorId)
                    || !TourCorrectionService.hash(extraction.getExtractedData()).equals(review.extractionSha256)
                    || !Objects.equals(v3.provenance().sourceSha256(),review.documentSha256)
                    || changes.stream().anyMatch(c->!TourConfirmationPolicy.FIELDS.contains(c.field())))throw inconsistent();
            var assessment=mapper.readValue(review.assessmentJson,TourSourceAssessment.class);
            if(assessment.findings()==null)throw inconsistent();
            var findings=assessment.findings().stream().filter(f->f.bookingIndex()==index).toList();
            for(Change change:changes)if(findings.stream().noneMatch(f->f.field().equals(change.field()) &&
                    (change.field().equals("lifecycle")?f.outcome()==TourSourceAssessment.Outcome.USER_REPORTED_LIFECYCLE_CLARIFICATION:
                     f.outcome()==TourSourceAssessment.Outcome.SOURCE_SUPPORTED_BY_AI_REVIEW)))throw inconsistent();
            result.add(new AcceptedReview(review.id,review.version,review.acceptedBy,review.acceptedAt,changes,findings));
        }
        if(lastId!=null && result.stream().noneMatch(r->r.reviewId().equals(lastId)))throw inconsistent();
        return List.copyOf(result);
    }
    private static boolean couldApply(SupplementalReadingFact.Scope scope,int index){
        return scope.kind()!=SupplementalReadingFact.ScopeKind.BOOKINGS || scope.bookingIndexes().contains(index);
    }
    private static CurrentBooking current(Reservation r){
        return r==null?null:new CurrentBooking(r.getType(),r.getName(),r.getProvider(),r.getConfirmationNumber(),
                r.getConfirmationNumberType(),
                r.getStatus(),r.getStartDateTime(),r.getEndDateTime(),r.getScheduleTimeZone(),r.getRequiredArrivalAt(),r.getLocation(),
                r.getStructuredLocation(),r.getEndingLocation(),r.getEndingPlaceId(),r.getEndingLocationSource(),
                        r.getEndingLocationVersion(),
                r.getEndpointClarification(),r.getEndpointUpdate());
    }
    private static BookingInformation result(Long id,Reservation reservation,SourceStatus status,String reason){
        return new BookingInformation(id,reservation==null?Presence.RESERVATION_DELETED:Presence.SAVED,current(reservation),
                new Source(status,reason,null));
    }
    private static IllegalArgumentException inconsistent(){return new IllegalArgumentException("Inconsistent booking provenance");}
    private static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Reservation not found");}
}
