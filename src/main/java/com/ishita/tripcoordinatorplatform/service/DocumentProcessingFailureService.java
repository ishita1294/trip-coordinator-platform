package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.TravelDocument;
import com.ishita.tripcoordinatorplatform.model.TravelDocumentProcessingStatus;
import com.ishita.tripcoordinatorplatform.notification.DocumentNotices;
import com.ishita.tripcoordinatorplatform.repository.DocumentProcessingOutboxRepository;
import com.ishita.tripcoordinatorplatform.repository.TravelDocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
public class DocumentProcessingFailureService {
    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingFailureService.class);

    private final TravelDocumentRepository documents;
    private final DocumentProcessingOutboxRepository outbox;
    private final DocumentNotices notices;

    public DocumentProcessingFailureService(TravelDocumentRepository documents,
            DocumentProcessingOutboxRepository outbox,
            DocumentNotices notices) {
        this.outbox = outbox;
        this.documents = documents;
        this.notices = notices;
    }

    public enum FailureResult { OWNERSHIP_LOST, RETRY, FAILED }
    public static final String EXTRACTION_TIMEOUT = "EXTRACTION_TIMEOUT";

    // The row lock orders this with claims and finalization; only the current attempt writes.
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public FailureResult recordFailure(Long documentId, UUID attemptId, String code,
                                       boolean terminal, int invalidOutputLimit, int maxAttempts) {
        Objects.requireNonNull(attemptId, "Processing attempt ID is required");
        var document = documents.findForProcessingFailure(documentId).orElse(null);
        if (document == null || document.getProcessingStatus() != TravelDocumentProcessingStatus.PROCESSING
                || !attemptId.equals(document.getProcessingAttemptId())) return FailureResult.OWNERSHIP_LOST;
        document.setProcessingFailureCount(document.getProcessingFailureCount() + 1);
        if ("INVALID_EXTRACTION".equals(code))
            document.setProcessingInvalidOutputCount(document.getProcessingInvalidOutputCount() + 1);
        if (EXTRACTION_TIMEOUT.equals(code))
            document.setProcessingExtractionTimeoutCount(document.getProcessingExtractionTimeoutCount() + 1);
        boolean failed = terminal || document.getProcessingDeliveryCount() >= maxAttempts
                || document.getProcessingAttemptCount() >= maxAttempts
                || document.getProcessingFailureCount() >= maxAttempts || document.getProcessingInvalidOutputCount() >= invalidOutputLimit
                // This durable per-job count survives restarts and intervening non-timeout failures.
                || (EXTRACTION_TIMEOUT.equals(code) && document.getProcessingExtractionTimeoutCount() >= 2);
        document.setProcessingLastErrorCode(code);
        document.setProcessingAttemptId(null);
        document.setProcessingStartedAt(null);
        if (!failed) {
            document.setProcessingStatus(TravelDocumentProcessingStatus.QUEUED);
            document.setProcessingFailedAt(null);
            return FailureResult.RETRY;
        }
        document.setProcessingStatus(TravelDocumentProcessingStatus.FAILED);
        document.setProcessingFailedAt(Instant.now());
        markJobFailed(document);
        tellUploader(document);
        return FailureResult.FAILED;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public boolean recoverExpiredFinalAttempt(Long documentId, UUID jobId, UUID attemptId,
                                               java.time.Instant cutoff, int maxDeliveries) {
        var document = documents.findForProcessingFailure(documentId).orElse(null);
        if (document == null || document.getProcessingStatus() != TravelDocumentProcessingStatus.PROCESSING
                || attemptId == null || !attemptId.equals(document.getProcessingAttemptId())
                || !Objects.equals(jobId, document.getProcessingJobId())
                || document.getProcessingStartedAt() == null || document.getProcessingStartedAt().isAfter(cutoff)
                || (document.getProcessingDeliveryCount() < maxDeliveries
                        && document.getProcessingAttemptCount() < maxDeliveries)) return false;
        document.setProcessingFailureCount(document.getProcessingFailureCount() + 1);
        document.setProcessingLastErrorCode("RETRIES_EXHAUSTED");
        document.setProcessingStatus(TravelDocumentProcessingStatus.FAILED);
        document.setProcessingFailedAt(java.time.Instant.now());
        document.setProcessingAttemptId(null);document.setProcessingStartedAt(null);
        markJobFailed(document);
        tellUploader(document);
        return true;
    }

    // A failed notice is only logged, so it cannot undo the saved failure.
    private void tellUploader(TravelDocument document) {
        try {
            notices.readingFailed(document);
        } catch (RuntimeException problem) {
            log.warn("Could not queue the 'could not be read' notice for document {}", document.getId(), problem);
        }
    }

    private void markJobFailed(TravelDocument document) {
        if (document.getProcessingJobId() == null) {
            // Older queue messages carry no job ID; the document lock stops a new request being queued meanwhile.
            outbox.markLatestLegacyJobFailed(document.getId(),document.getProcessingFailedAt());
        } else if (outbox.markGenerationFailed(document.getId(),document.getProcessingJobId(),document.getProcessingFailedAt()) != 1) {
            throw new IllegalStateException("Processing job provenance is unavailable; failure transaction rolled back");
        }
    }

}
