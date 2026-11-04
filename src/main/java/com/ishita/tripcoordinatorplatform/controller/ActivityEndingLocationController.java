package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.*;
import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import com.ishita.tripcoordinatorplatform.request.ActivityEndingLocationRequest;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import org.springframework.web.bind.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/**
 * Lets trip members read, and editors change, where an activity booking ends. Anything that names a place is checked against Google by its
 * place ID, and changes are stored as an amendment so the original statement is kept.
 */
@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ActivityEndingLocationController {
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    private final CoreTripOperations authorization;
    private final CurrentUser current;
    private final TripAccessService access;
    private final com.ishita.tripcoordinatorplatform.repository.ActivityEndpointUpdateRepository amendments;
    private final ReservationRepository reservations;
    private final PlacesProvider places;
    private final GoogleRequestBudget budget;

    public ActivityEndingLocationController(CoreTripOperations authorization, CurrentUser current, TripAccessService access,
            ReservationRepository reservations, PlacesProvider places, GoogleRequestBudget budget,
            com.ishita.tripcoordinatorplatform.repository.ActivityEndpointUpdateRepository amendments) {
        this.amendments = amendments;
        this.authorization = authorization;
        this.current = current;
        this.access = access;
        this.reservations = reservations;
        this.places = places;
        this.budget = budget;
    }

    /** The ending place looked up by its place ID, together with the ending-location version it was looked up for. */
    public record Resolved(long version, com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination place) {}

    /**
     * Looks up the activity's saved ending place by its place ID and returns it; refuses a stale version or a booking with no saved place
     * ID.
     */
    @GetMapping("/trips/{tripId}/reservations/{reservationId}/ending-location")
    public Resolved resolve(@PathVariable Long tripId, @PathVariable Long reservationId, @RequestParam long version) {
        Long actor = current.require().getId();
        access.requireMember(tripId, actor);
        authorization.reservation(tripId, reservationId);
        var booking = reservations.findById(reservationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reservation not found for this trip"));
        if (booking.getEndingLocationVersion() != version)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The activity endpoint changed. Refresh the selected window.");
        if (booking.getEndingPlaceId() == null)
            throw new IllegalArgumentException("This endpoint has no saved Google place identity.");
        budget.begin("activity-ending-location-read", actor);
        try {
            var place = places.destination(booking.getEndingPlaceId());
            if (place == null || !booking.getEndingPlaceId().equals(place.id()) || place.coordinates() == null)
                throw new IllegalArgumentException("The activity ending place could not be verified.");
            return new Resolved(version, place);
        } finally {
            budget.end();
        }
    }

    /**
     * Saves the user's chosen ending location for an activity. A place ID is verified first; the booking is then locked and rechecked, and
     * an amendment is stored when the facts changed.
     */
    @PutMapping("/trips/{tripId}/reservations/{reservationId}/ending-location")
    public Reservation update(@PathVariable Long tripId, @PathVariable Long reservationId,
            @jakarta.validation.Valid @RequestBody ActivityEndingLocationRequest request) {
        Long actor = current.require().getId();
        access.requireEditor(tripId, actor);
        authorization.reservation(tripId, reservationId);
        request.validate();
        if (request.version() == null)
            throw new IllegalArgumentException("Refresh the activity endpoint version before saving.");
        var existing = reservations.endingMetadata(tripId, reservationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reservation not found for this trip"));
        if (existing.getType() != com.ishita.tripcoordinatorplatform.model.ReservationType.ACTIVITY)
            throw new IllegalArgumentException("Only activity bookings have an activity endpoint.");
        if (existing.getVersion() != request.version())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The activity endpoint changed. Refresh before saving.");

        // Verify submitted provider identity before the short write transaction; permission is rechecked during the write.
        boolean same = "SAME_AS_MEETING_POINT".equals(request.choice());
        var meeting = existing.meeting();
        if (same && (meeting.getName() == null || meeting.getName().isBlank())
                && (meeting.getAddress() == null || meeting.getAddress().isBlank()))
            throw new IllegalArgumentException("The booking has no meeting point to confirm as its endpoint.");
        if (same && request.placeId() != null && (meeting.getName() == null || meeting.getName().isBlank()
                || (meeting.getLatitude() == null && (meeting.getAddress() == null || meeting.getAddress().isBlank()))))
            throw new IllegalArgumentException("The meeting venue needs a name and geographic context before verifying its identity.");
        com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination verified = null;
        if (request.placeId() != null) {
            budget.begin("activity-ending-location", actor);
            try {
                var place = places.destination(request.placeId());
                if (place == null || !request.placeId().equals(place.id()) || place.coordinates() == null)
                    throw new IllegalArgumentException("Selected ending-place identity could not be verified.");
                verified = place;
                if (same) {
                    if (!com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver.matchesConfirmedMeeting(meeting,
                            place))
                        throw new IllegalArgumentException(
                                "The selected place does not sufficiently match the confirmed meeting venue. Review the meeting "
                                        + "information or explicitly choose a different endpoint.");
                } else {
                    var selected = new com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates(
                            request.location().getLatitude().doubleValue(), request.location().getLongitude().doubleValue());
                    if (place.coordinates().distanceMetersTo(selected) > 1)
                        throw new IllegalArgumentException("Selected ending-place identity does not match its coordinates.");
                }
            } finally {
                budget.end();
            }
        }
        final var verifiedPlace = verified;
        return authorization.write(tripId, () -> {
            var reservation = reservations.lockEndingLocation(tripId, reservationId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reservation not found for this trip"));
            // The documentary guard read can already have attached this entity through OSIV.
            // Refresh under the acquired row lock before checking versions or meeting evidence.
            entityManager.refresh(reservation);
            if (reservation.getEndingLocationVersion() != request.version())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "The activity endpoint changed. Refresh before saving.");
            if (same && !Reservation.sameLocation(meeting, reservation.getStructuredLocation()))
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "The meeting location changed during verification. Refresh before saving.");
            String before = snapshot(reservation);
            long previousVersion = reservation.getEndingLocationVersion();
            boolean factChange = !sameFact(reservation, request, verifiedPlace);
            var previousLocation = reservation.getEndingLocation();
            boolean preserveText = !factChange && "LOCATION".equals(request.choice()) && reservation.getEndingPlaceId() == null
                    && request.placeId() != null;
            // Coordinates supplied without a provider identity are a user report, not routing evidence.
            var effective = request;
            if ("LOCATION".equals(request.choice()) && request.placeId() == null) {
                var text = new com.ishita.tripcoordinatorplatform.model.Location();
                text.setName(request.location().getName());
                text.setAddress(request.location().getAddress());
                effective = new ActivityEndingLocationRequest(request.choice(), text, null, request.version());
            }
            reservation.reviewEndingLocation(effective);
            if (factChange || preserveText) {
                var amendment = new com.ishita.tripcoordinatorplatform.model.ActivityEndpointUpdate();
                amendment.reservationId = reservationId;
                amendment.tripId = tripId;
                amendment.actorId = actor;
                amendment.extractionId = reservation.getConfirmedExtraction() == null ? null : reservation.getConfirmedExtraction().getId();
                amendment.reportedAt = reservation.getEndingLocationReviewedAt();
                amendment.previousVersion = previousVersion;
                amendment.endpointVersion = reservation.getEndingLocationVersion();
                amendment.kind = factChange ? "USER_REPORTED_ENDPOINT_AMENDMENT" : "GEOGRAPHIC_ENRICHMENT";
                amendment.choice = request.choice();
                var report = preserveText ? previousLocation : same ? reservation.getStructuredLocation() : request.location();
                if (report != null) {
                    amendment.reportedName = report.getName();
                    amendment.reportedAddress = report.getAddress();
                }
                amendment.previousJson = before;
                amendment.currentJson = snapshot(reservation, request.choice(), report, request.placeId());
                reservation.linkEndpointUpdate(amendments.saveAndFlush(amendment));
            }
            return reservations.save(reservation);
        });
    }

    /** Turns a rejected request into a 400 response with the reason. */
    @ExceptionHandler(IllegalArgumentException.class)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> invalid(IllegalArgumentException failure) {
        return org.springframework.http.ResponseEntity.badRequest().body(java.util.Map.of("detail", failure.getMessage()));
    }

    /** Works out the booking's current ending choice (unknown, same as meeting point or a location) from where it came from. */
    private static String choice(Reservation booking) {
        return "USER_CONFIRMED_SAME_AS_MEETING".equals(booking.getEndingLocationSource()) ? "SAME_AS_MEETING_POINT"
                : booking.getEndingLocationSource() == null || "UNKNOWN".equals(booking.getEndingLocationSource()) ? "UNKNOWN" : "LOCATION";
    }

    /**
     * True when the submitted ending does not change what is already saved; adding a place ID to a matching saved description counts as
     * the same.
     */
    private static boolean sameFact(Reservation booking, ActivityEndingLocationRequest request,
            com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination verified) {
        if (!choice(booking).equals(request.choice()))
            return false;
        if (!"LOCATION".equals(request.choice()))
            return true;
        if (booking.getEndingPlaceId() != null)
            return booking.getEndingPlaceId().equals(request.placeId());
        // Adding map identity to an unchanged textual assertion is geographic enrichment.
        if (request.placeId() != null)
            return verified != null && com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver
                    .matchesConfirmedMeeting(booking.getEndingLocation(), verified);
        var old = booking.getEndingLocation();
        return old != null && java.util.Objects.equals(old.getName(), request.location().getName())
                && java.util.Objects.equals(old.getAddress(), request.location().getAddress());
    }

    /** Describes the booking's current ending as JSON, for the amendment history. */
    private static String snapshot(Reservation booking) {
        return snapshot(booking, choice(booking), booking.getEndingLocation(), booking.getEndingPlaceId());
    }

    /** Describes the given ending choice, place and location as JSON, for the amendment history. */
    private static String snapshot(Reservation booking, String choice, com.ishita.tripcoordinatorplatform.model.Location location,
            String placeId) {
        var json = new tools.jackson.databind.json.JsonMapper().createObjectNode();
        json.put("choice", choice);
        json.put("placeId", placeId);
        json.put("source", booking.getEndingLocationSource());
        json.put("version", booking.getEndingLocationVersion());
        if (location != null) {
            json.put("name", location.getName());
            json.put("address", location.getAddress());
        }
        return json.toString();
    }
}
