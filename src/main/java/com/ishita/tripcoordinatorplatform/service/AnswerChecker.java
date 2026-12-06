package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;

import com.ishita.tripcoordinatorplatform.assistant.AssistantAnswerSanitizer;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.FocusAction;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.Reply;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.SourceKind;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.response.AIConversationTurnResponse;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

// Checks the model's reply against what this turn really read, then saves it as the answer.
final class AnswerChecker {
    // Same logger as the service so every Ask AI log line keeps one source.
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    // Read by the chat screen to show the "Your itinerary" source chip.
    static final String ITINERARY_SOURCE = "Your itinerary";
    private static final Pattern PLACE_TOKEN = Pattern.compile("\\{place:([^{}]*)\\}");
    private final LookupHistory history;
    private final LookupRunner runner;
    private final ChatTopic chatTopic;
    private final AIConversationTurnService turns;
    private final JsonMapper json;

    AnswerChecker(LookupHistory history, LookupRunner runner, ChatTopic chatTopic, AIConversationTurnService turns, JsonMapper json) {
        this.history = history;
        this.runner = runner;
        this.chatTopic = chatTopic;
        this.turns = turns;
        this.json = json;
    }

    AIConversationTurnResponse complete(Reply reply) {
        long started = System.nanoTime();
        boolean saved = false;
        try {
            if (reply == null || reply.answer() == null || reply.answer().isBlank() || reply.answer().length() > 14000
                    || reply.focusAction() == null || reply.discussedReservationIds() == null
                    || reply.discussedReservationIds().size() > 20
                    || reply.sources() == null || reply.sources().size() > 20 || reply.discussedTripIds().size() > 20)
                throw new AnswerError("INVALID_ASSISTANT_REPLY");
            // Recheck successful reads before returning the answer. Discard the reply if data or permissions changed.
            for (var read : history.successfulReads.entrySet()) {
                history.checkAccess();
                if (!read.getValue().equals(json.writeValueAsString(runner.execute(read.getKey(), true))))
                    throw new AnswerError("BOOKING_STATE_CHANGED");
            }
            var context = chatTopic.afterReply(reply);
            // The server builds the "Sources:" footer itself; anything the model wrote of that kind is removed first.
            String answer = AssistantAnswerSanitizer.clean(reply.answer());
            if (answer == null)
                throw new AnswerError("INVALID_ANSWER_TEXT");
            var citations = new LinkedHashSet<String>();
            for (var source : reply.sources()) {
                if (source == null || source.kind() == null || !history.identified.contains(source.reservationId()))
                    throw new AnswerError("INVALID_SOURCE_REFERENCE");
                var info = history.information.get(source.reservationId());
                String citation = "Booking #" + source.reservationId();
                if (source.kind() != SourceKind.CURRENT_BOOKING) {
                    if (info == null || info.source().status() != BookingInformation.SourceStatus.AVAILABLE
                            || info.source().details() == null)
                        throw new AnswerError("INVALID_SOURCE_REFERENCE");
                    var details = info.source().details();
                    if (source.kind() == SourceKind.ACCEPTED_CORRECTION && details.acceptedReviews().isEmpty())
                        throw new AnswerError("INVALID_SOURCE_REFERENCE");
                    citation += " — "
                            + (source.kind() == SourceKind.ORIGINAL_DOCUMENT ? "original document #" : "accepted review of document #")
                            + details.documentId() + ", booking " + (details.bookingIndex() + 1);
                } else {
                    if (info != null && info.current() == null)
                        throw new AnswerError("INVALID_SOURCE_REFERENCE");
                    citation += " — current saved booking";
                }
                citations.add(citation);
            }
            if (history.successfulReads.keySet().stream().anyMatch(call -> call instanceof ReadOnlyAssistantTool.ReadItinerary))
                citations.add(ITINERARY_SOURCE);
            if (!citations.isEmpty())
                answer += "\n\nSources: " + String.join("; ", citations) + ".";
            var placeIds = citedPlaceIds(reply, answer);
            checkPlaceReferences(placeIds, answer);
            var shownPlaces = placeIds.stream().filter(history.offeredPlaces::containsKey).map(history.offeredPlaces::get).toList();
            var windowId = shownPlaces.isEmpty() ? null : history.offeredWindowId;
            var startAt = shownPlaces.isEmpty() ? null : history.offeredStartAt;
            if (!history.offeredPlaces.isEmpty())
                log.info("Ask AI explore cited requestId={} offered={} cited={}", history.claim.turn().requestId(),
                        history.offeredPlaces.size(), shownPlaces.size());
            history.checkAccess();
            long persistenceStarted = System.nanoTime();
            try {
                var result = turns.finish(history.tripId, history.id, history.actor, history.claim.turn().requestId(), answer, context,
                        placeIds, windowId, startAt, visitMinutes(shownPlaces));
                saved = true;
                return result.withPlaces(shownPlaces, windowId, startAt, history.offeredTimeZone)
                        .withOptions(reply.options());
            } finally {
                log.info("Ask AI stage=persistence requestId={} durationMs={} outcome={}", history.claim.turn().requestId(),
                        elapsed(persistenceStarted), saved ? "saved" : "failed");
            }
        } finally {
            log.info("Ask AI stage=finalization requestId={} durationMs={} outcome={}", history.claim.turn().requestId(),
                    elapsed(started), saved ? "saved" : "failed");
        }
    }

    // The visit length each card was planned with, kept so a reopened "Plan this" fits the same free time.
    private static Map<String, Integer> visitMinutes(List<ExploreCard> cards) {
        var minutes = new HashMap<String, Integer>();
        for (var card : cards) {
            var place = card.place();
            if (place.visitStartsAt() == null || place.visitEndsAt() == null)
                continue;
            long length = Duration.between(place.visitStartsAt(), place.visitEndsAt()).toMinutes();
            if (length >= 1 && length <= 1440)
                minutes.put(place.placeId(), (int) length);
        }
        return minutes;
    }

    private List<String> citedPlaceIds(Reply reply, String answer) {
        var ids = new LinkedHashSet<>(reply.suggestedPlaceIds());
        var token = PLACE_TOKEN.matcher(answer);
        while (token.find())
            ids.add(token.group(1));
        return List.copyOf(ids);
    }

    // A cited id must be an Explore card offered this turn or an itinerary stop read this turn; only the cards are shown.
    private void checkPlaceReferences(List<String> placeIds, String answer) {
        for (String placeId : placeIds) {
            if (!PlaceIds.isValid(placeId) || !(history.offeredPlaces.containsKey(placeId) || history.itineraryPlaces.contains(placeId)))
                throw new AnswerError("INVALID_PLACE_REFERENCE");
        }
        for (var name : history.offeredNames.values()) {
            if (name.matcher(answer).find())
                throw new AnswerError("PLACE_NAME_IN_ANSWER");
        }
    }

    AIConversationTurnResponse budgetReached() {
        String message = "This turn reached its read limit. I haven't completed the remaining checks. You can ask me to continue.";
        if (history.pending != null)
            message += " The last booking search has more results; its next page is " + history.pending.nextPage() + " (zero-based).";
        if (history.pendingTrips != null)
            message += " The last trip search has more results; its next page is " + history.pendingTrips.nextPage() + " (zero-based).";
        return complete(
                new Reply(message, FocusAction.KEEP, null, List.of(), List.of(), FocusAction.KEEP, null, List.of(), null, List.of(), List.of()));
    }
}
