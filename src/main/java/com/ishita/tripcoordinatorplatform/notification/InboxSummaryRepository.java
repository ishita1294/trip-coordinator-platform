package com.ishita.tripcoordinatorplatform.notification;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface InboxSummaryRepository extends JpaRepository<InboxSummary, Long> {
    /**
     * Records that the inbox was opened. Returns 1 if the person was away (or has never opened it) and 0 if not, in one
     * statement, so of two simultaneous opens only one gets 1.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO inbox_summaries (user_id, last_opened_at) VALUES (:userId, :now)
            ON CONFLICT (user_id) DO UPDATE SET last_opened_at = :now WHERE inbox_summaries.last_opened_at <= :awayBefore
            """)
    int startVisit(@Param("userId") Long userId, @Param("now") Instant now, @Param("awayBefore") Instant awayBefore);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE InboxSummary s SET s.lastOpenedAt = :now WHERE s.userId = :userId")
    void updateLastOpened(@Param("userId") Long userId, @Param("now") Instant now);

    // Only if it is still the time of this visit: an open since then has already set a newer one.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE InboxSummary s SET s.lastOpenedAt = :newTime WHERE s.userId = :userId AND s.lastOpenedAt = :currentTime")
    void changeLastOpened(@Param("userId") Long userId, @Param("newTime") Instant newTime, @Param("currentTime") Instant currentTime);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE InboxSummary s SET s.summary = :summary, s.coversUpTo = :coversUpTo WHERE s.userId = :userId")
    void saveSummary(@Param("userId") Long userId, @Param("summary") String summary, @Param("coversUpTo") Instant coversUpTo);
}
