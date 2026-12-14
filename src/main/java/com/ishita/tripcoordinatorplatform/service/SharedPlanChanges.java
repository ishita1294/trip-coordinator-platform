package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.PendingPlanChange;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.notification.PlanNotices;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.repository.PendingPlanChangeRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/** Tells the group when a plan everyone is on is added, moved or removed, once the edits have settled. */
@Service
public class SharedPlanChanges {
    private static final Logger log = LoggerFactory.getLogger(SharedPlanChanges.class);
    private static final Duration SETTLE_TIME = Duration.ofMinutes(2);

    private final PendingPlanChangeRepository pending;
    private final ItineraryItemRepository items;
    private final ItineraryItemParticipantRepository participants;
    private final TripMemberRepository members;
    private final ItineraryConflictService conflicts;
    private final PlanNotices notices;
    private final ObjectProvider<CurrentUser> currentUser;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public SharedPlanChanges(PendingPlanChangeRepository pending, ItineraryItemRepository items,
                             ItineraryItemParticipantRepository participants, TripMemberRepository members,
                             ItineraryConflictService conflicts, PlanNotices notices,
                             ObjectProvider<CurrentUser> currentUser, ObjectProvider<Clock> clock,
                             PlatformTransactionManager manager) {
        this.pending = pending;
        this.items = items;
        this.participants = participants;
        this.members = members;
        this.conflicts = conflicts;
        this.notices = notices;
        this.currentUser = currentUser;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.transaction = new TransactionTemplate(manager);
    }

    @Transactional
    public void added(ItineraryItem item) {
        if (isShared(item)) {
            waitToSend(new PendingPlanChange(item, signedInUserId(), true));
        }
    }

    /** Call before an item is edited or deleted, while it still shows how it was. */
    @Transactional
    public void changing(ItineraryItem item) {
        PendingPlanChange change = pending.findByItemId(item.getId()).orElse(null);
        if (change == null) {
            if (!isShared(item)) return;
            change = new PendingPlanChange(item, signedInUserId(), false);
        } else if (!Objects.equals(change.getActorUserId(), signedInUserId())) {
            change.setActorUserId(null);
        }
        waitToSend(change);
    }

    @Transactional(readOnly = true)
    public List<PendingPlanChange> findDue() {
        return pending.findBySendAtLessThanEqual(clock.instant());
    }

    /** Sends every due update, one transaction each, and returns how many could not be sent. */
    public int sendDueChanges() {
        int failed = 0;
        for (PendingPlanChange change : findDue()) {
            try {
                transaction.executeWithoutResult(status -> sendIfDue(change.getItemId()));
            } catch (RuntimeException problem) {
                log.warn("Could not send the update for plan {}", change.getItemId(), problem);
                failed++;
            }
        }
        return failed;
    }

    @Transactional
    public void sendIfDue(Long itemId) {
        PendingPlanChange change = pending.findByItemId(itemId).orElse(null);
        // It may have been edited again since it was found.
        if (change == null || change.getSendAt().isAfter(clock.instant())) return;
        pending.delete(change);

        List<TripMember> others = members.findByTrip_Id(change.getTrip().getId()).stream()
                .filter(member -> !member.getUser().getId().equals(change.getActorUserId()))
                .toList();
        ItineraryItem item = items.findById(itemId).orElse(null);
        if (item == null) {
            if (!change.isAdded()) notices.removed(change, others);
            return;
        }
        if (change.isAdded()) {
            notices.added(change, item, others);
        } else if (change.timeChanged(item) || change.timeZoneChanged(item) || change.placeChanged(item)) {
            notices.moved(change, item, others);
        } else {
            return;
        }
        for (TripMember member : others) {
            List<ItineraryItem> clashes = newClashes(change, item, member);
            if (!clashes.isEmpty()) notices.clash(change, item, member, clashes);
        }
    }

    /** The member's other plans that the shared plan overlaps now but didn't before. */
    private List<ItineraryItem> newClashes(PendingPlanChange change, ItineraryItem item, TripMember member) {
        if (!participants.existsByItineraryItem_IdAndTripMember_Id(item.getId(), member.getId())) return List.of();
        ItineraryItem before = new ItineraryItem();
        before.setTimeZone(change.timeZoneChanged(item) ? change.getOldTimeZone() : item.getTimeZone());
        return conflicts.findParticipantConflicts(change.getTrip().getId(), item.getId(), member.getId()).stream()
                .filter(other -> change.isAdded() || !conflicts.overlaps(before, change.getOldStart(), change.getOldEnd(), other))
                .toList();
    }

    boolean isShared(ItineraryItem item) {
        if (item.getItinerary().getTrip().getTripType() != TripType.GROUP) return false;
        int memberCount = members.findByTrip_Id(item.getItinerary().getTrip().getId()).size();
        return memberCount > 1 && participants.countByItineraryItem_Id(item.getId()) == memberCount;
    }

    private void waitToSend(PendingPlanChange change) {
        change.setSendAt(clock.instant().plus(SETTLE_TIME).truncatedTo(ChronoUnit.MICROS));
        pending.save(change);
    }

    private Long signedInUserId() {
        return currentUser.getObject().require().getId();
    }
}
