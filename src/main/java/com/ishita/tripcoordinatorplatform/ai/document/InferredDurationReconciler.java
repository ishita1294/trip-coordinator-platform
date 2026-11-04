package com.ishita.tripcoordinatorplatform.ai.document;

import com.ishita.tripcoordinatorplatform.ai.document.BookingFact.Basis;
import com.ishita.tripcoordinatorplatform.ai.document.BookingFact.Field;
import com.ishita.tripcoordinatorplatform.ai.document.BookingFact.Status;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Drops a duration the model only guessed from context when it contradicts a start and an end that the document itself
 * gives. A typical case is an updated booking that moves the start and says when the walk ends, while the model copies the
 * old booking's length: the start and end are what the traveller needs, so the guessed length is discarded instead of
 * rejecting the whole booking.
 *
 * <p>Runs only on freshly generated model output (stored extractions stay strictly validated). It never touches a duration
 * the document states outright, never runs when the start or end is itself missing, unclear or calculated, and never
 * changes the start or end. Every other defect is left for the validator to reject.
 */
final class InferredDurationReconciler {
    /** Which booking had its guessed duration removed, for the log. */
    record Change(int bookingIndex) {}

    record Result(List<TourReading.Booking> bookings, List<Change> changes) {}

    private InferredDurationReconciler() {}

    /** Returns the bookings with any contradicting guessed duration removed, plus what was changed. */
    static Result reconcile(List<TourReading.Booking> bookings) {
        if (bookings == null) return new Result(null, List.of());
        var reconciled = new ArrayList<TourReading.Booking>();
        var changes = new ArrayList<Change>();
        for (var booking : bookings) {
            if (booking != null && shouldDrop(booking)) {
                reconciled.add(withDuration(booking, missing(booking.durationMinutes())));
                changes.add(new Change(booking.bookingIndex()));
            } else {
                reconciled.add(booking);
            }
        }
        return new Result(reconciled, changes);
    }

    private static boolean shouldDrop(TourReading.Booking b) {
        var duration = b.durationMinutes();
        if (duration == null || duration.status() != Status.CLEAR || duration.value() == null
                || duration.interpretation() == null || duration.interpretation().basis() != Basis.CONTEXT_INTERPRETED) return false;
        if (!statedByDocument(b.start()) || !statedByDocument(b.end())) return false;
        if (otherFactDependsOnDuration(b)) return false;
        return contradicts(b, duration.value());
    }

    /** A time read from the document's own wording (word for word or by reading its context), never one worked out by arithmetic. */
    private static boolean statedByDocument(ReadingFact<TourBookingFacts.LocalMoment> fact) {
        if (fact == null || fact.status() != Status.CLEAR || fact.value() == null || fact.interpretation() == null) return false;
        var basis = fact.interpretation().basis();
        return (basis == Basis.EXPLICIT || basis == Basis.CONTEXT_INTERPRETED) && fact.interpretation().calculation() == null;
    }

    /** True when start plus the duration does not land on the stated end (measured on the clock, or in the booking's zone when known). */
    private static boolean contradicts(TourReading.Booking b, int minutes) {
        var start = b.start().value().toLocalDateTime();
        var end = b.end().value().toLocalDateTime();
        var zone = zoneOf(b);
        if (zone == null) return !start.plusMinutes(minutes).equals(end);
        var offsetsStart = zone.getRules().getValidOffsets(start);
        var offsetsEnd = zone.getRules().getValidOffsets(end);
        // An ambiguous or non-existent local time is for the validator to refuse, not for this class to second-guess.
        if (offsetsStart.size() != 1 || offsetsEnd.size() != 1) return false;
        return !Duration.between(start.toInstant(offsetsStart.getFirst()), end.toInstant(offsetsEnd.getFirst()))
                .equals(Duration.ofMinutes(minutes));
    }

    private static ZoneId zoneOf(TourReading.Booking b) {
        var zone = b.timezone();
        if (zone == null || zone.status() != Status.CLEAR || zone.value() == null) return null;
        return ZoneId.getAvailableZoneIds().contains(zone.value()) ? ZoneId.of(zone.value()) : null;
    }

    /** Another fact that was worked out from the duration would be left dangling, so then the duration is kept for the validator to judge. */
    private static boolean otherFactDependsOnDuration(TourReading.Booking b) {
        var facts = new TourReadingValidator().fields(b).values();
        for (var fact : facts) {
            if (fact == null || fact.interpretation() == null) continue;
            if (references(fact.interpretation().dependencies())) return true;
            var calculation = fact.interpretation().calculation();
            if (calculation != null && references(calculation.operands())) return true;
        }
        for (var rule : b.temporalConstraints())
            if (rule.fact().interpretation() != null && references(rule.fact().interpretation().dependencies()))
                return true;
        return false;
    }

    private static boolean references(List<ReadingFact.Reference> references) {
        return references != null && references.stream().anyMatch(r -> r.field() == Field.DURATION_MINUTES);
    }

    /** The same booking with only its duration fact replaced. */
    private static TourReading.Booking withDuration(TourReading.Booking b, ReadingFact<Integer> duration) {
        return new TourReading.Booking(b.bookingIndex(), b.name(), b.provider(), b.bookingReference(), b.start(), b.end(),
                b.timezone(), duration, b.requiredArrival(), b.arrivalLeadMinutes(), b.meetingPoint(), b.endingPoint(),
                b.instructions(), b.conditions(), b.temporalConstraints(), b.lifecycle(), b.replaces());
    }

    /** The same fact as MISSING: nothing stated, nothing claimed, with a note of why. */
    private static ReadingFact<Integer> missing(ReadingFact<Integer> guessed) {
        return new ReadingFact<>(Status.MISSING, null, List.of(), List.of(),
                "A duration guessed from context contradicted the stated start and end, so it was dropped",
                List.of(), new ReadingFact.Interpretation(Basis.NOT_ESTABLISHED, List.of(), null));
    }
}
