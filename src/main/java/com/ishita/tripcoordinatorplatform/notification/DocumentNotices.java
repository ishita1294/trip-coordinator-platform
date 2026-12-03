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

// Documents are private to the uploader, so only they are told, and only while they can still edit the trip.
@Component
public class DocumentNotices {
    private static final Logger log = LoggerFactory.getLogger(DocumentNotices.class);

    private final NotificationService notifications;
    private final TripMemberRepository members;
    private final PlatformTransactionManager transactions;

    public DocumentNotices(NotificationService notifications, TripMemberRepository members,
            PlatformTransactionManager transactions) {
        this.notifications = notifications;
        this.members = members;
        this.transactions = transactions;
    }

    public void documentIsReady(TravelDocument document) {
        afterSave(document, readyMessage(document));
    }

    public void readingFailed(TravelDocument document) {
        afterSave(document, failedMessage(document));
    }

    // A rolled-back document gets no notice.
    private void afterSave(TravelDocument document, NewNotification message) {
        Long documentId = document.getId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    addInNewTransaction(documentId, message);
                }
            });
        } else {
            addInNewTransaction(documentId, message);
        }
    }

    private static String keyFor(Long documentId, UUID processingJobId) {
        return "document-ready:" + documentId + ":" + processingJobId;
    }

    private static String failureKeyFor(Long documentId, UUID processingJobId) {
        return "document-reading-failed:" + documentId + ":" + processingJobId;
    }

    private void addInNewTransaction(Long documentId, NewNotification message) {
        try {
            var template = new TransactionTemplate(transactions);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.executeWithoutResult(status -> add(message));
        } catch (RuntimeException problem) {
            log.warn("Could not add the notice for document {}", documentId, problem);
        }
    }

    private void add(NewNotification message) {
        if (message.userId() == null || !canReview(message)) return;
        notifications.createIfNotThere(message);
    }

    private static NewNotification readyMessage(TravelDocument document) {
        return new NewNotification(document.getUploadedByUserId(), tripId(document), NotificationKind.ACTION,
                "DOCUMENT_READY", document.getOriginalFileName() + " is ready to review", "",
                documentsLink(document), keyFor(document.getId(), document.getProcessingJobId()), false);
    }

    private static NewNotification failedMessage(TravelDocument document) {
        return new NewNotification(document.getUploadedByUserId(), tripId(document), NotificationKind.INFO,
                "DOCUMENT_READING_FAILED", document.getOriginalFileName() + " could not be read",
                "You can upload it again or add the booking by hand.", documentsLink(document),
                failureKeyFor(document.getId(), document.getProcessingJobId()), false);
    }

    private static Long tripId(TravelDocument document) {
        return document.getTrip().getId();
    }

    private static String documentsLink(TravelDocument document) {
        return "/trips/" + tripId(document) + "/documents/" + document.getId();
    }

    private boolean canReview(NewNotification message) {
        return members.findByTrip_IdAndUser_Id(message.tripId(), message.userId())
                .map(TripMember::getRole).filter(role -> role != TripMemberRole.VIEWER).isPresent();
    }
}
