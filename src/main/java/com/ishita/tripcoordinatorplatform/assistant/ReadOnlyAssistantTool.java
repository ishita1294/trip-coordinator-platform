package com.ishita.tripcoordinatorplatform.assistant;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemFlexibility;
import com.ishita.tripcoordinatorplatform.model.ReservationType;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import com.ishita.tripcoordinatorplatform.response.GroupExplorePlace;
import com.ishita.tripcoordinatorplatform.service.TripDiscoveryService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public final class ReadOnlyAssistantTool {
    public static final int MAX_WINDOW_ID_LENGTH = 200;

    public static final int MIN_START_FROM_LENGTH = 2;
    public static final int MAX_START_FROM_LENGTH = 120;

    public static final int MAX_ITINERARY_ITEMS = 60;

    private ReadOnlyAssistantTool() {}

    public sealed interface Call permits DiscoverBookings, ReadBooking, DiscoverTrips, ExploreSearch, ExploreGroup, ReadItinerary {}

    // startAt is a 24-hour "HH:mm" local to the window; the search checks it. A null activity means no filter.
    public record ExploreSearch(String windowId, String startAt, ExplorePreference activity, String startFrom) implements Call {
        public ExploreSearch {
            checkWindowId(windowId);
            if (startAt != null && (startAt.isBlank() || startAt.length() > 10))
                throw new IllegalArgumentException("Invalid start time");
            startFrom = trimAndCheckStartFrom(startFrom);
        }
    }

    public record ExploreGroup(String windowId, ExplorePreference activity, String startFrom) implements Call {
        public ExploreGroup {
            checkWindowId(windowId);
            startFrom = trimAndCheckStartFrom(startFrom);
        }
    }

    private static void checkWindowId(String windowId) {
        if (windowId != null && (windowId.isBlank() || windowId.length() > MAX_WINDOW_ID_LENGTH))
            throw new IllegalArgumentException("Invalid free-time window ID");
    }

    private static String trimAndCheckStartFrom(String startFrom) {
        if (startFrom == null)
            return null;
        var trimmed = startFrom.trim();
        if (trimmed.length() < MIN_START_FROM_LENGTH || trimmed.length() > MAX_START_FROM_LENGTH)
            throw new IllegalArgumentException("Invalid starting point");
        return trimmed;
    }

    // Null dates mean the whole trip. tripId is used only when the conversation has no trip.
    public record ReadItinerary(LocalDate fromDate, LocalDate toDate, Long tripId) implements Call {}

    public record DiscoverTrips(TripDiscoveryService.Criteria criteria) implements Call {}

    public enum BookingScope { TRIP, ALL_ACCESSIBLE_TRIPS }

    public record DiscoverBookings(BookingDiscoveryCriteria criteria, Long tripId, BookingScope scope, BookingDaySearch daySearch,
            boolean includeDetails) implements Call {
        public DiscoverBookings {
            if (scope == null)
                scope = BookingScope.TRIP;
        }
    }

    public record ReadBooking(Long reservationId, Long tripId) implements Call {}

    public sealed interface Result permits Discovery, Information, Failure, Trips, ExploreOutcome, GroupOutcome, ItineraryRead {}

    public enum ExploreStatus { CHOOSE_WINDOW, FOUND, NOTHING_FITS, SEARCH_UNFINISHED, NEEDS_MEETING_POINT }

    public record ExploreWindow(String id, LocalDate date, String timeZone, LocalDateTime localStart, LocalDateTime localEnd,
            Long minutes) {}

    public record ExplorePlace(String placeId, String whyItFits, VisitFeasibility.Status status, Long travelMinutes,
            Instant visitStartsAt, Instant visitEndsAt, Instant opensAt, Instant closesAt, boolean usualHours) {
        public ExplorePlace withWhyItFits(String text) {
            return new ExplorePlace(placeId, text, status, travelMinutes, visitStartsAt, visitEndsAt, opensAt, closesAt, usualHours);
        }
    }

    public record ExploreAttribution(String name, String uri) {}

    // Google content, so it is only shown for the live reply: not saved and not sent to the model.
    public record ExploreCard(ExplorePlace place, String name, String address, String mapsUri, List<ExploreAttribution> attributions) {}

    public record ExploreOutcome(ExploreStatus status, String windowId, String timeZone, List<ExploreWindow> windows,
            List<ExplorePlace> places, List<String> warnings, @JsonIgnore List<ExploreCard> cards,
            Map<String, Integer> leftOut, boolean startedFromHotel,
            @JsonInclude(JsonInclude.Include.NON_NULL) String startPlaceId,
            @JsonInclude(JsonInclude.Include.NON_NULL) ExploreWindow window) implements Result {
        public ExploreOutcome {
            windows = List.copyOf(windows);
            places = List.copyOf(places);
            warnings = List.copyOf(warnings);
            cards = List.copyOf(cards);
            leftOut = Map.copyOf(leftOut);
        }
    }

    // Nothing about any one traveller: no diet checks, preference counts or warnings. The cards go to the screen only.
    public record GroupOutcome(ExploreStatus status, String windowId, String timeZone, List<ExploreWindow> windows,
            List<ExplorePlace> places, @JsonIgnore List<GroupExplorePlace> cards,
            @JsonInclude(JsonInclude.Include.NON_NULL) ExploreWindow window) implements Result {
        public GroupOutcome {
            windows = List.copyOf(windows);
            places = List.copyOf(places);
            cards = List.copyOf(cards);
        }
    }

    public enum ItineraryKind { BOOKING, EXPLORE_STOP, OTHER }

    // Local times in timeZone. title is null and placeId set only for an Explore stop.
    // includesYou is true when the asker is on the item; going lists the names of everyone on it.
    public record ItineraryEntry(Long itemId, LocalDateTime start, LocalDateTime end, String timeZone,
            ItineraryKind kind, ItineraryItemFlexibility flexibility, String title, Long reservationId, ReservationType type,
            String placeId, boolean includesYou, List<String> going) {}

    public record ItineraryRead(LocalDate fromDate, LocalDate toDate, List<ItineraryEntry> items, boolean truncated)
            implements Result {
        public ItineraryRead {
            items = List.copyOf(items);
        }
    }

    public record Trips(TripDiscoveryService.Result value) implements Result {}

    public record BookingDetail(Long reservationId, Long tripId, BookingInformation information, Failure failure) {
        public BookingDetail {
            if ((information == null) == (failure == null))
                throw new IllegalArgumentException("A detail read must contain information or an explicit failure");
        }
    }

    public record Discovery(BookingDiscoveryResult value, Long tripId,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<BookingDetail> details) implements Result {
        public Discovery {
            if (details == null)
                details = List.of();
            details = List.copyOf(details);
        }
    }

    public record Information(BookingInformation value, Long tripId) implements Result {}

    public enum Error { INVALID_ARGUMENT, NOT_FOUND, FORBIDDEN, CONFLICT, UNAVAILABLE, NO_FREE_TIME, NO_START_POINT, START_NOT_FOUND,
            LIMIT_REACHED }

    public record Failure(Error code, String message) implements Result {}
}
