package com.ishita.tripcoordinatorplatform.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Turns the reasons the booking and itinerary services give for refusing a booking into plain sentences a traveller can act on.
 * Without this, every such refusal reached the screen as the same vague "review could not be completed" message.
 */
final class BookingSaveFailures {
    static final String ALREADY_IN_ITINERARY = "ITINERARY_ITEM_ALREADY_EXISTS";
    static final String PARTICIPANTS_REQUIRED = "BOOKING_PARTICIPANTS_REQUIRED";
    static final String TIMES_INVALID = "BOOKING_TIMES_INVALID";
    static final String NUMBER_USED = "BOOKING_NUMBER_ALREADY_USED";
    static final String NOT_SAVED = "BOOKINGS_NOT_SAVED";

    private BookingSaveFailures() {}

    /** Describes why saving one booking was refused; nothing has been saved because the whole confirmation is rolled back. */
    static TourCorrectionException explain(ResponseStatusException refusal, String bookingName, String confirmationNumber) {
        var name = bookingName == null || bookingName.isBlank() ? "This booking" : bookingName;
        var reason = refusal.getReason() == null ? "" : refusal.getReason();
        return switch (reason) {
            case ItineraryItemService.REASON_ALREADY_EXISTS -> new TourCorrectionException(HttpStatus.CONFLICT,
                    ALREADY_IN_ITINERARY, name + " is already in your itinerary at that time. Remove the duplicate or "
                            + "confirm only the new bookings.");
            case ItineraryItemService.REASON_PARTICIPANT_NEEDED -> new TourCorrectionException(HttpStatus.BAD_REQUEST,
                    PARTICIPANTS_REQUIRED, "Choose who is taking part in each booking before confirming.");
            case ItineraryItemService.REASON_END_BEFORE_START, "Reservation end time cannot be before start time" ->
                new TourCorrectionException(HttpStatus.BAD_REQUEST, TIMES_INVALID,
                        "The end time of " + name + " is before its start time. Please correct the times.");
            case ReservationService.REASON_NUMBER_USED -> new TourCorrectionException(HttpStatus.BAD_REQUEST, NUMBER_USED,
                    numberUsed(confirmationNumber));
            default -> notSaved();
        };
    }

    /** The sentence for a confirmation number that is already saved on the trip. */
    static String numberUsed(String confirmationNumber) {
        return confirmationNumber == null || confirmationNumber.isBlank()
                ? "A booking with this confirmation number is already saved on this trip."
                : "A booking with confirmation number " + confirmationNumber + " is already saved on this trip.";
    }

    /** The catch-all sentence, used when the real cause is not one we can explain; the cause is written to the server log. */
    static TourCorrectionException notSaved() {
        return new TourCorrectionException(HttpStatus.INTERNAL_SERVER_ERROR, NOT_SAVED,
                "We couldn't save these bookings. Nothing was changed. Please try again, and contact support if it keeps happening.");
    }
}
