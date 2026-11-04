package com.ishita.tripcoordinatorplatform.auth;

import com.ishita.tripcoordinatorplatform.model.TravelDocument;
import com.ishita.tripcoordinatorplatform.model.TravelDocumentProcessingStatus;
import com.ishita.tripcoordinatorplatform.repository.TravelDocumentRepository;
import com.ishita.tripcoordinatorplatform.response.TravelDocumentSummaryResponse;
import com.ishita.tripcoordinatorplatform.service.DocumentProgress;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;

/** Limits source documents to their uploader, who must also have the required trip role. Documents without a recorded uploader are not exposed; confirmed trip records remain shared. */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class DocumentAccessService {
    private final CurrentUser current;
    private final TripAccessService trips;
    private final TravelDocumentRepository documents;
    /** The live processing step shown on the documents screen; when absent the screen keeps its generic status text. */
    @Autowired(required = false)
    private DocumentProgress progress;
    public DocumentAccessService(CurrentUser current, TripAccessService trips, TravelDocumentRepository documents) {
        this.current=current; this.trips=trips; this.documents=documents;
    }
    public Long upload(Long tripId) {
        Long actor=current.require().getId(); trips.requireEditor(tripId,actor); return actor;
    }
    public void require(Long tripId, Long documentId, boolean write) {
        Long actor=current.require().getId();
        if(write) trips.requireEditor(tripId,actor); else trips.requireMember(tripId,actor);
        if(!documents.existsByIdAndTrip_IdAndUploadedByUserId(documentId,tripId,actor))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found");
    }
    public List<TravelDocumentSummaryResponse> list(Long tripId) {
        Long actor=current.require().getId(); trips.requireMember(tripId,actor);
        return documents.findAllByTrip_IdAndUploadedByUserIdOrderByUploadedAtDescIdDesc(tripId,actor)
                .stream().map(document -> TravelDocumentSummaryResponse.from(document, liveStep(document))).toList();
    }

    /**
     * The short live step ("Found 3 bookings", "Saving") for a document that is being processed right now. It is only given for
     * the attempt that is currently running, so a retried or finished attempt can never show an old step.
     */
    private String liveStep(TravelDocument document) {
        if (progress == null || document.getProcessingStatus() != TravelDocumentProcessingStatus.PROCESSING) return null;
        return progress.text(document.getId(), document.getProcessingAttemptId()).orElse(null);
    }
}
