package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.FocusAction;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.Reply;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.BookingSearch;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.ResourceReference;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.ResourceType;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.WorkingSet;
import com.ishita.tripcoordinatorplatform.response.AIConversationResponse;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// What the conversation is about after a reply: the booking and trip in focus, what was discussed, and the group in view.
final class ChatTopic {
    // Same logger as the service so every Ask AI log line keeps one source.
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    private final LookupHistory history;
    private final AIConversationService conversations;
    private final Long initialTripId;

    ChatTopic(LookupHistory history, AIConversationService conversations, Long initialTripId) {
        this.history = history;
        this.conversations = conversations;
        this.initialTripId = initialTripId;
    }

    ConversationContext afterReply(Reply reply) {
        var known = new LinkedHashSet<Long>(history.identified);
        for (var r : history.claim.context().discussed())
            known.add(r.id());
        if (history.claim.context().focus() != null)
            known.add(history.claim.context().focus().id());
        if (history.claim.context().workingSet() != null)
            history.claim.context().workingSet().group().forEach(ref -> known.add(ref.id()));
        if (!known.containsAll(reply.discussedReservationIds()))
            throw new AnswerError("INVALID_CONTEXT_REFERENCE");
        var priorReferences = new LinkedHashMap<Long, ResourceReference>();
        if (history.claim.context().workingSet() != null)
            for (var ref : history.claim.context().workingSet().group())
                priorReferences.put(ref.id(), conversations.bookingReference(initialTripId, ref));
        for (var reference : history.claim.context().discussed())
            priorReferences.put(reference.id(), conversations.bookingReference(initialTripId, reference));
        if (history.claim.context().focus() != null)
            priorReferences.put(history.claim.context().focus().id(),
                    conversations.bookingReference(initialTripId, history.claim.context().focus()));
        history.bookingTrips.forEach(
                (booking, target) -> priorReferences.put(booking, new ResourceReference(ResourceType.BOOKING, booking, target)));
        var focus = history.claim.context().focus() == null ? null : priorReferences.get(history.claim.context().focus().id());
        if (reply.focusAction() == FocusAction.SET) {
            if (reply.focusReservationId() == null || !known.contains(reply.focusReservationId()))
                throw new AnswerError("INVALID_CONTEXT_REFERENCE");
            focus = priorReferences.get(reply.focusReservationId());
        } else {
            if (reply.focusReservationId() != null)
                throw new AnswerError("INVALID_CONTEXT_REFERENCE");
            if (reply.focusAction() == FocusAction.CLEAR)
                focus = null;
        }
        var discussed = new LinkedHashSet<ResourceReference>();
        for (var ref : history.claim.context().discussed())
            discussed.add(priorReferences.get(ref.id()));
        for (Long booking : reply.discussedReservationIds()) {
            var ref = priorReferences.get(booking);
            discussed.remove(ref);
            discussed.add(ref);
        }
        if (focus != null) {
            discussed.remove(focus);
            discussed.add(focus);
        }
        while (discussed.size() > 20)
            discussed.remove(discussed.getFirst());
        var knownTrips = new LinkedHashSet<Long>(history.identifiedTrips);
        knownTrips.addAll(history.claim.context().discussedTripIds());
        if (history.claim.context().focusTripId() != null)
            knownTrips.add(history.claim.context().focusTripId());
        if (!knownTrips.containsAll(reply.discussedTripIds()))
            throw invalidTripReference("DISCUSSED_TRIP_NOT_KNOWN", reply, knownTrips);
        Long tripFocus = history.claim.context().focusTripId();
        if (reply.tripFocusAction() == FocusAction.SET) {
            if (reply.focusTripId() == null || !knownTrips.contains(reply.focusTripId()))
                throw invalidTripReference("SET_TRIP_FOCUS_NOT_KNOWN", reply, knownTrips);
            tripFocus = reply.focusTripId();
        } else {
            // A trip given without SET is a harmless slip: keep the old focus and answer, rather than failing the turn.
            if (reply.focusTripId() != null)
                log.info("Ask AI stage=reply_trip_validation requestId={} reason=TRIP_FOCUS_WITHOUT_SET outcome=ignored",
                        history.claim.turn().requestId());
            if (reply.tripFocusAction() == FocusAction.CLEAR)
                tripFocus = null;
        }
        var discussedTrips = new LinkedHashSet<Long>(history.claim.context().discussedTripIds());
        discussedTrips.addAll(reply.discussedTripIds());
        if (tripFocus != null)
            discussedTrips.add(tripFocus);
        discussedTrips.removeIf(t -> !conversations.canAccessTrip(t, history.actor));
        if (tripFocus != null && !conversations.canAccessTrip(tripFocus, history.actor))
            tripFocus = null;
        while (discussedTrips.size() > 20)
            discussedTrips.remove(discussedTrips.getFirst());
        var working = workingSet(reply, priorReferences);
        var context = new ConversationContext(1, focus, List.copyOf(discussed), history.pending, tripFocus,
                List.copyOf(discussedTrips), history.pendingTrips, history.claim.context().historyAfterSequence(), working);
        var unavailable = new HashSet<Long>();
        for (var ref : conversations.authorize(history.tripId, history.id, history.actor).references())
            if (ref.reference().type() == ResourceType.BOOKING
                    && ref.availability() == AIConversationResponse.Availability.UNAVAILABLE
                    && !history.identified.contains(ref.reference().id()))
                unavailable.add(ref.reference().id());
        history.information.forEach((booking, value) -> {
            if (value.presence() == BookingInformation.Presence.RESERVATION_DELETED)
                unavailable.add(booking);
        });
        if (!unavailable.isEmpty())
            context = new ConversationContext(1, focus != null && unavailable.contains(focus.id()) ? null : focus,
                    discussed.stream().filter(r -> !unavailable.contains(r.id())).toList(), history.pending, tripFocus,
                    List.copyOf(discussedTrips), history.pendingTrips, history.claim.context().historyAfterSequence(), working);
        return context;
    }

    private AnswerError invalidTripReference(String reason, Reply reply, Set<Long> knownTrips) {
        log.info(
                "Ask AI stage=reply_trip_validation requestId={} reason={} discussedTripsKnown={} tripFocusSet={} focusTripPresent={} "
                        + "focusTripKnown={}",
                history.claim.turn().requestId(), reason, knownTrips.containsAll(reply.discussedTripIds()),
                reply.tripFocusAction() == FocusAction.SET, reply.focusTripId() != null,
                reply.focusTripId() != null && knownTrips.contains(reply.focusTripId()));
        return new AnswerError("INVALID_TRIP_REFERENCE");
    }

    private WorkingSet workingSet(Reply reply, Map<Long, ResourceReference> references) {
        var previous = history.claim.context().workingSet();
        List<ResourceReference> group;
        if (reply.groupAction() == FocusAction.KEEP)
            group = previous == null ? List.of() : previous.group();
        else if (reply.groupAction() == FocusAction.CLEAR)
            group = List.of();
        else if (reply.groupAction() == FocusAction.SET) {
            if (reply.discussedReservationIds().isEmpty())
                throw new AnswerError("INVALID_CONTEXT_REFERENCE");
            group = reply.discussedReservationIds().stream().distinct().map(references::get).toList();
        } else if (!reply.discussedReservationIds().isEmpty()) {
            group = reply.discussedReservationIds().stream().distinct().map(references::get).toList();
            // A partial answer keeps the established group, including after access to a trip was revoked.
            if (previous != null && history.searchedGroups.isEmpty() && reply.focusAction() != FocusAction.SET
                    && previous.group().containsAll(group))
                group = previous.group();
        } else if (reply.focusAction() == FocusAction.SET)
            group = List.of(references.get(reply.focusReservationId()));
        else if (!history.searchedGroups.isEmpty() || reply.focusAction() == FocusAction.CLEAR
                || reply.tripFocusAction() == FocusAction.SET
                        && !Objects.equals(reply.focusTripId(), history.claim.context().focusTripId()))
            group = List.of();
        else
            group = previous == null ? List.of() : previous.group();
        BookingSearch search = null;
        if (!history.searchedGroups.isEmpty()) {
            var ids = group.stream().map(ResourceReference::id).toList();
            // A group combined from unrelated searches has no single authoritative query descriptor.
            for (var entry : history.searchedGroups.entrySet())
                if (history.searchedGroups.size() == 1 || entry.getValue().containsAll(ids))
                    search = entry.getKey();
        } else if (previous != null && previous.group().containsAll(group) && reply.focusAction() != FocusAction.CLEAR
                && reply.groupAction() != FocusAction.CLEAR
                && !(reply.tripFocusAction() == FocusAction.SET
                        && !Objects.equals(reply.focusTripId(), history.claim.context().focusTripId())))
            search = previous.search();
        return group.isEmpty() && search == null ? null : new WorkingSet(group, search);
    }
}
