package com.ishita.tripcoordinatorplatform.notification;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for the Updates inbox. Every read and change is limited to one user's own rows. */
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /**
     * Adds a message unless the same user already has one with the same dedupe key. The database itself decides,
     * so it is safe when two copies of the app (or two requests) try at the same moment. Returns 1 if added, 0 if it was already there.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO notifications (user_id, trip_id, kind, type, title, body, link, created_at, deliver_after, dedupe_key)
            VALUES (:userId, :tripId, :kind, :type, :title, :body, :link, :createdAt, :deliverAfter, :dedupeKey)
            ON CONFLICT (user_id, dedupe_key) DO NOTHING
            """)
    int insertIfNotThere(@Param("userId") Long userId, @Param("tripId") Long tripId, @Param("kind") String kind,
                         @Param("type") String type, @Param("title") String title, @Param("body") String body,
                         @Param("link") String link, @Param("createdAt") Instant createdAt,
                         @Param("deliverAfter") Instant deliverAfter, @Param("dedupeKey") String dedupeKey);

    /** One page of a user's visible messages, newest first, starting just after the given position. */
    @Query("""
            SELECT n FROM Notification n
            WHERE n.userId = :userId AND n.deliverAfter <= :now AND n.kind IN :kinds
              AND (:unreadOnly = false OR n.readAt IS NULL)
              AND (n.deliverAfter < :beforeTime OR (n.deliverAfter = :beforeTime AND n.id < :beforeId))
            ORDER BY n.deliverAfter DESC, n.id DESC
            """)
    List<Notification> page(@Param("userId") Long userId, @Param("now") Instant now,
                            @Param("kinds") Collection<NotificationKind> kinds, @Param("unreadOnly") boolean unreadOnly,
                            @Param("beforeTime") Instant beforeTime, @Param("beforeId") Long beforeId, Pageable limit);

    long countByUserIdAndDeliverAfterLessThanEqualAndReadAtIsNull(Long userId, Instant now);

    List<Notification> findTop20ByUserIdAndTypeInAndReadAtIsNullAndDeliverAfterLessThanEqualOrderByDeliverAfterDesc(
            Long userId, Collection<String> types, Instant now);

    boolean existsByIdAndUserIdAndDeliverAfterLessThanEqual(Long id, Long userId, Instant now);

    Optional<Notification> findByUserIdAndDedupeKey(Long userId, String dedupeKey);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Notification n SET n.readAt = :now WHERE n.id = :id AND n.userId = :userId AND n.readAt IS NULL")
    int markRead(@Param("id") Long id, @Param("userId") Long userId, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Notification n SET n.readAt = :now
            WHERE n.userId = :userId AND n.deliverAfter <= :now AND n.kind IN :kinds AND n.readAt IS NULL
            """)
    int markAllRead(@Param("userId") Long userId, @Param("kinds") Collection<NotificationKind> kinds, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Notification n SET n.doneAt = :now, n.readAt = COALESCE(n.readAt, :now)
            WHERE n.userId = :userId AND n.dedupeKey = :dedupeKey AND n.doneAt IS NULL
            """)
    int markDone(@Param("userId") Long userId, @Param("dedupeKey") String dedupeKey, @Param("now") Instant now);

    /**
     * Closes this user's "document is ready to review" actions that no longer apply: the document was confirmed or
     * deleted, or it was processed again so a newer reading replaced the one the action was about.
     * An action belongs to the reading named in its dedupe key "document-ready:{document id}:{processing job id}".
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE notifications n SET done_at = :now, read_at = COALESCE(n.read_at, :now)
            WHERE n.user_id = :userId AND n.type = 'DOCUMENT_READY' AND n.done_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM travel_documents d
                              WHERE d.trip_id = n.trip_id
                                AND n.dedupe_key = 'document-ready:' || d.id || ':' || d.processing_job_id::text
                                AND d.processing_status = 'REVIEW_REQUIRED')
            """)
    int closeFinishedDocumentActions(@Param("userId") Long userId, @Param("now") Instant now);

    /** Closes this user's invite actions once the invite is no longer pending. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE notifications n SET done_at = :now, read_at = COALESCE(n.read_at, :now)
            WHERE n.user_id = :userId AND n.type = 'TRIP_INVITE' AND n.done_at IS NULL
              -- dedupe_key format comes from InviteNotices
              AND NOT EXISTS (SELECT 1 FROM trip_invites i
                              WHERE n.dedupe_key = 'trip-invite:' || i.id AND i.status = 'PENDING')
            """)
    int closeFinishedInviteActions(@Param("userId") Long userId, @Param("now") Instant now);
}
