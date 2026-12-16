package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;

import com.ishita.tripcoordinatorplatform.assistant.BookingTemporalContext;
import com.ishita.tripcoordinatorplatform.assistant.PastBookingStatus;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.BookingScope;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverBookings;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverTrips;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Discovery;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreGroup;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreSearch;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreStatus;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Failure;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.GroupOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Information;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ReadBooking;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ReadItinerary;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Result;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

// Runs one read-only tool for the turn and prepares its result for the model.
final class LookupRunner {
    // Same logger as the service so every Ask AI log line keeps one source.
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    private final AssistantReadOnlyTools tools;
    private final JsonMapper json;
    private final LookupHistory history;

    LookupRunner(AssistantReadOnlyTools tools, JsonMapper json, LookupHistory history) {
        this.tools = tools;
        this.json = json;
        this.history = history;
    }

    String withTemporalContext(Result result, String payload) {
        var timing = new LinkedHashMap<Long, BookingTemporalContext>();
        if (result instanceof Discovery discovery)
            for (var candidate : discovery.value().candidates())
                timing.put(candidate.reservationId(), BookingTemporalContext.derive(history.asOf, candidate.type(), candidate.start(),
                        candidate.end(), candidate.timeZone()));
        if (result instanceof Information information && information.value().current() != null) {
            var booking = information.value().current();
            timing.put(information.value().reservationId(),
                    BookingTemporalContext.derive(history.asOf, booking.type(), booking.start(), booking.end(), booking.timeZone()));
        }
        if (timing.isEmpty())
            return payload;
        var node = (ObjectNode) json.readTree(payload);
        node.set("temporalContext", json.valueToTree(timing));
        PastBookingStatus.mark(node, PastBookingStatus.pastIds(timing));
        return json.writeValueAsString(node);
    }

    Result execute(ReadOnlyAssistantTool.Call call, boolean revalidation) {
        long started = System.nanoTime();
        Result result = null;
        String operation = switch (call) {
        case DiscoverTrips ignored -> "findTrips";
        case DiscoverBookings ignored -> "findBookings";
        case ReadBooking ignored -> "getBookingInformation";
        case ExploreSearch ignored -> "explorePlaces";
        case ExploreGroup ignored -> "explorePlacesForEveryone";
        case ReadItinerary ignored -> "readItinerary";
        };
        try {
            return result = tools.execute(history.tripId, history.id, call);
        } catch (RuntimeException failure) {
            // Not the message: it can hold user text or place names.
            log.warn("Ask AI stage={} operation={} requestId={} failure={}", revalidation ? "revalidation_read" : "tool",
                    operation, history.claim.turn().requestId(), failure.getClass().getSimpleName());
            throw failure;
        } finally {
            log.info("Ask AI stage={} operation={} requestId={} durationMs={} outcome={}", revalidation ? "revalidation_read" : "tool",
                    operation, history.claim.turn().requestId(), elapsed(started),
                    result == null ? "failed" : result instanceof Failure failure ? failure.code().name() : "returned");
            if (call instanceof DiscoverBookings search)
                logDiscovery(search, result, revalidation, elapsed(started));
        }
    }

    private void logDiscovery(DiscoverBookings search, Result result, boolean revalidation, long durationMs) {
        // Argument values stay in memory; only field names and counters are logged.
        try {
            var c = search.criteria();
            var normalized = c == null ? null
                    : new BookingDiscoveryCriteria(c.reservationId(), normalizedFilter(c.bookingReference()),
                            normalizedFilter(c.name()), normalizedFilter(c.provider()), c.type(), c.date(), c.fromDate(), c.toDate(),
                            c.contextReservationId(), c.page(), c.pageSize(), c.mode());
            var key = new DiscoverBookings(normalized,
                    search.tripId() == null && search.scope() == BookingScope.TRIP ? history.tripId : search.tripId(),
                    search.scope(), search.daySearch(), search.includeDetails());
            Integer previous = history.discoveryArguments.get(key);
            if (!revalidation && previous == null)
                history.discoveryArguments.put(key, history.discoveryArguments.size() + 1);
            var filters = new ArrayList<String>();
            if (c != null) {
                if (c.reservationId() != null)
                    filters.add("reservationId");
                if (normalizedFilter(c.bookingReference()) != null)
                    filters.add("bookingReference");
                if (normalizedFilter(c.name()) != null)
                    filters.add("name");
                if (normalizedFilter(c.provider()) != null)
                    filters.add("provider");
                if (c.type() != null)
                    filters.add("type");
                if (c.date() != null)
                    filters.add("date");
                if (c.fromDate() != null)
                    filters.add("fromDate");
                if (c.toDate() != null)
                    filters.add("toDate");
                if (c.contextReservationId() != null)
                    filters.add("contextReservationId");
            }
            if (search.daySearch() != null)
                filters.add("daySearch");
            Discovery discovery = result instanceof Discovery d ? d : null;
            long succeeded = discovery == null ? 0 : discovery.details().stream().filter(d -> d.information() != null).count();
            long failed = discovery == null ? 0 : discovery.details().stream().filter(d -> d.failure() != null).count();
            int returned = discovery == null ? 0 : discovery.value().candidates().size();
            String enrichment = !search.includeDetails() ? "NOT_REQUESTED"
                    : discovery == null ? "FAILED"
                            : returned == 0 ? "EMPTY"
                                    : succeeded == returned ? "COMPLETE"
                                            : failed == returned ? "FAILED" : succeeded + failed < returned ? "INCOMPLETE" : "PARTIAL";
            var detailFailures = discovery == null ? List.of()
                    : discovery.details().stream().filter(d -> d.failure() != null)
                            .map(d -> d.failure().code().name()).distinct().sorted().toList();
            log.info(
                    "Ask AI stage=discovery_summary requestId={} round={} phase={} scope={} mode={} filters={} page={} pageSize={} "
                            + "includeDetails={} resultStatus={} nameMatching={} totalMatches={} returnedCount={} hasMore={} "
                            + "enrichment={} detailsSucceeded={} detailsFailed={} detailFailureCategories={} normalizedRepeat={} "
                            + "repeatOfSearch={} durationMs={}",
                    history.claim.turn().requestId(), history.modelCalls,
                    revalidation ? "revalidation" : history.preloading ? "preload" : "tool", search.scope(),
                    c == null ? null : c.mode(), filters, c == null ? null : c.page(), c == null ? null : c.pageSize(),
                    search.includeDetails(),
                    discovery != null ? discovery.value().status() : result instanceof Failure f ? f.code() : "EXECUTION_FAILED",
                    discovery == null ? null
                            : discovery.value().nameMatching() != null ? discovery.value().nameMatching()
                                    : c != null && normalizedFilter(c.name()) != null ? "LITERAL" : "NOT_APPLICABLE",
                    discovery == null ? null : discovery.value().totalMatches(), returned,
                    discovery == null ? null : discovery.value().hasMoreCandidates(),
                    enrichment, succeeded, failed, detailFailures, previous != null, previous, durationMs);
        } catch (RuntimeException ignored) {
            // Diagnostics are optional, so a failure here is dropped.
        }
    }

    private String normalizedFilter(String value) {
        return value == null || value.isBlank() ? null : value.strip().toLowerCase(Locale.ROOT);
    }

    boolean searchRan(Result result) {
        if (result instanceof ExploreOutcome outcome)
            return outcome.status() != ExploreStatus.CHOOSE_WINDOW;
        if (result instanceof GroupOutcome group)
            return group.status() != ExploreStatus.CHOOSE_WINDOW && group.status() != ExploreStatus.NEEDS_MEETING_POINT;
        if (!(result instanceof Failure failure))
            return false;
        return failure.code() == ReadOnlyAssistantTool.Error.UNAVAILABLE || failure.code() == ReadOnlyAssistantTool.Error.CONFLICT
                || failure.code() == ReadOnlyAssistantTool.Error.START_NOT_FOUND;
    }
}
