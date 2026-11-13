package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.model.TravelDocument;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells the person who uploaded a document that it is ready to review.
 * The only person told is the uploader (documents are private to them), and only while they can still edit the trip,
 * which for a solo trip means the owner. The notice is added after the document's own save has finished, and a
 * problem here is only logged, so a notice can never stop a document from becoming ready.
 * Every new reading of the same document (after it is processed again) gets its own notice.
 * When the document is confirmed, deleted or read again the old action is ticked off automatically (see NotificationService).
 */
@Component
public class DocumentReadyNotices {
    private static final Logger log = LoggerFactory.getLogger(DocumentReadyNotices.class);

    private final NotificationService notifications;
    private final TripMemberRepository members;
    private final PlatformTransactionManager transactions;

    public DocumentReadyNotices(NotificationService notifications, TripMemberRepository members,
                                PlatformTransactionManager transactions) {
        this.notifications = notifications;
        this.members = members;
        this.transactions = transactions;
    }

    /** Call when a document has just become ready to review. */
    public void documentIsReady(TravelDocument document) {
        var notice = new Notice(document.getId(), document.getTrip().getId(), document.getOriginalFileName(),
                document.getUploadedByUserId(), document.getProcessingJobId());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    addInNewTransaction(notice);
                }
            });
        } else {
            addInNewTransaction(notice);
        }
    }

    /**
     * The dedupe key of the "ready to review" message for one reading of a document. Each time the document is
     * processed again it gets a new job id, so every new review gets its own notice while the same reading never gets two.
     */
    public static String keyFor(Long documentId, UUID processingJobId) {
        return "document-ready:" + documentId + ":" + processingJobId;
    }

    private void addInNewTransaction(Notice notice) {
        try {
            var template = new TransactionTemplate(transactions);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.executeWithoutResult(status -> add(notice));
        } catch (RuntimeException problem) {
            log.warn("Could not add the 'ready to review' notice for document {}", notice.documentId(), problem);
        }
    }

    private void add(Notice notice) {
        if (notice.uploaderId() == null || !canReview(notice)) return;
        notifications.createIfNotThere(new NewNotification(notice.uploaderId(), notice.tripId(), NotificationKind.ACTION,
                "DOCUMENT_READY", notice.fileName() + " is ready to review", "",
                "/trips/" + notice.tripId() + "/documents", keyFor(notice.documentId(), notice.jobId()), false));
    }

    private boolean canReview(Notice notice) {
        return members.findByTrip_IdAndUser_Id(notice.tripId(), notice.uploaderId())
                .map(TripMember::getRole).filter(role -> role != TripMemberRole.VIEWER).isPresent();
    }

    private record Notice(Long documentId, Long tripId, String fileName, Long uploaderId, UUID jobId) {
    }
}
