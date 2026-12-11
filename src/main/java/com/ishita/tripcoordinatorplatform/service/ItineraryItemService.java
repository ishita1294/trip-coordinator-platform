package com.ishita.tripcoordinatorplatform.service;

import java.time.ZoneId;
import java.util.Objects;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.*;
import com.ishita.tripcoordinatorplatform.request.CreateItineraryItemRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ItineraryItemService {
    /** Reasons this service gives for refusing an item; the document confirmation turns them into plain messages. */
    public static final String REASON_END_BEFORE_START = "Itinerary item end time cannot be before start time";
    public static final String REASON_ALREADY_EXISTS = "Itinerary item already exists";

    private final ItineraryItemRepository itineraryItemRepository;
    private final ItineraryRepository itineraryRepository;
    private final ActivityRepository activityRepository;
    private final ReservationRepository reservationRepository;
    private final ItineraryConflictService itineraryConflictService;
    private final ItineraryItemParticipantService itineraryItemParticipantService;
    private final TripMemberRepository tripMemberRepository;
    private final ItineraryItemParticipantRepository participantRepository;
    private final SharedPlanChanges sharedPlanChanges;

    public ItineraryItemService(
            ItineraryItemRepository itineraryItemRepository,
            ItineraryRepository itineraryRepository,
            ActivityRepository activityRepository,
            ReservationRepository reservationRepository,
            ItineraryConflictService itineraryConflictService,
            ItineraryItemParticipantService itineraryItemParticipantService,
            TripMemberRepository tripMemberRepository,
            ItineraryItemParticipantRepository participantRepository,
            SharedPlanChanges sharedPlanChanges
    ) {
        this.itineraryItemRepository = itineraryItemRepository;
        this.itineraryRepository = itineraryRepository;
        this.activityRepository = activityRepository;
        this.reservationRepository = reservationRepository;
        this.itineraryConflictService = itineraryConflictService;
        this.itineraryItemParticipantService = itineraryItemParticipantService;
        this.tripMemberRepository = tripMemberRepository;
        this.participantRepository = participantRepository;
        this.sharedPlanChanges = sharedPlanChanges;
    }

    /**
     * Checks an optional time zone sent with an item. Nothing sent (or blank) means "no zone". Anything else must be a real
     * zone name such as Area/City, otherwise the request is refused with a plain message. We never pick a zone ourselves.
     */
    static String checkedTimeZone(String timeZone) {
        if (timeZone == null || timeZone.isBlank())
            return null;
        String name = timeZone.trim();
        if (!ZoneId.getAvailableZoneIds().contains(name))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Time zone must be a zone name in the form Area/City.");
        return name;
    }

    @Transactional
    public ItineraryItem createItineraryItem(
            Long tripId,
            CreateItineraryItemRequest request
    ) {
        ItineraryItem item = createWithoutUpdate(tripId, request);
        sharedPlanChanges.added(item);
        return item;
    }

    /** For plans the group has already been told about, such as an agreed proposal. */
    @Transactional
    public ItineraryItem createWithoutUpdate(
            Long tripId,
            CreateItineraryItemRequest request
    ) {

        ItineraryItem item = new ItineraryItem();

        item.setTitle(request.getTitle());
        item.setStartDateTime(request.getStartDateTime());
        item.setEndDateTime(request.getEndDateTime());
        item.setFlexibility(request.getFlexibility());
        item.setTimeZone(checkedTimeZone(request.getTimeZone()));

        Long activityId = request.getActivityId();
        Long reservationId = request.getReservationId();

        if (item.getEndDateTime() != null
                && item.getEndDateTime().isBefore(item.getStartDateTime())) {
            throw new CodedStatusException(HttpStatus.BAD_REQUEST, "END_BEFORE_START", REASON_END_BEFORE_START);
        }



        Itinerary itinerary = itineraryRepository.findByTrip_Id(tripId)
                .orElseThrow(() ->
                        new CodedStatusException(HttpStatus.NOT_FOUND, "ITINERARY_NOT_FOUND", "Itinerary not found for this trip")
                );

        if (activityId != null && reservationId != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Itinerary item cannot reference both an activity and a reservation"
            );
        }

        if (activityId != null) {

            Activity activity = activityRepository.findById(activityId)
                    .orElseThrow(() ->
                            new ResponseStatusException(
                                    HttpStatus.NOT_FOUND,
                                    "Activity not found"
                            )
                    );

            if (!activity.getTrip().getId().equals(tripId)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Activity does not belong to this trip"
                );
            }

            item.setActivity(activity);
        }

        if (reservationId != null) {

            Reservation reservation = reservationRepository.findById(reservationId)
                    .orElseThrow(() ->
                            new ResponseStatusException(
                                    HttpStatus.NOT_FOUND,
                                    "Reservation not found"
                            )
                    );

            if (!reservation.getTrip().getId().equals(tripId)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Reservation does not belong to this trip"
                );
            }

            if(reservation.getConfirmedExtraction()!=null && (!Objects.equals(item.getStartDateTime(),reservation.getStartDateTime())
                    || !Objects.equals(item.getEndDateTime(),reservation.getEndDateTime())))
                throw new CodedStatusException(
                        HttpStatus.CONFLICT, "DOCUMENT_LINKED",
                        "Document-linked itinerary timing must match the authoritative booking.");
            item.setReservation(reservation);
        }

        Trip trip = itinerary.getTrip();

        List<Long> participantIds = request.getParticipantIds();
        if (trip.getTripType() == TripType.GROUP && (participantIds == null || participantIds.isEmpty())) {
            participantIds = tripMemberRepository.findByTrip_Id(tripId).stream().map(TripMember::getId).toList();
        }

        if (item.getStartDateTime().toLocalDate().isBefore(trip.getStartDate())
                || item.getStartDateTime().toLocalDate().isAfter(trip.getEndDate())) {

            throw new CodedStatusException(HttpStatus.BAD_REQUEST, "OUTSIDE_TRIP_DATES", "Itinerary item must be within trip dates");
        }



        item.setItinerary(itinerary);

        if (item.getEndDateTime() != null
                && item.getEndDateTime().isBefore(item.getStartDateTime())) {

            throw new CodedStatusException(HttpStatus.BAD_REQUEST, "END_BEFORE_START", REASON_END_BEFORE_START);
        }

        if (exactDuplicateExists(trip, request, item.getActivity(), participantIds)) {
            throw new CodedStatusException(HttpStatus.CONFLICT, "ALREADY_EXISTS", REASON_ALREADY_EXISTS);
        }

        ItineraryItem savedItem = itineraryItemRepository.save(item);

        assignParticipants(
                trip,
                savedItem,
                participantIds
        );

        return savedItem;
    }

    private void assignParticipants(
            Trip trip,
            ItineraryItem itineraryItem,
            List<Long> participantIds
    ) {

        if (trip.getTripType() == TripType.SOLO) {

            TripMember owner = tripMemberRepository
                    .findByTrip_Id(trip.getId())
                    .stream()
                    .filter(member -> member.getRole() == TripMemberRole.OWNER)
                    .findFirst()
                    .orElseThrow(() ->
                            new IllegalStateException(
                                    "Solo trip does not have an owner"
                            )
                    );

            itineraryItemParticipantService.addParticipant(
                    trip.getId(),
                    itineraryItem.getId(),
                    owner.getId()
            );

            return;
        }

        for (Long participantId : participantIds) {
            itineraryItemParticipantService.addParticipant(
                    trip.getId(),
                    itineraryItem.getId(),
                    participantId
            );
        }
    }

    public List<ItineraryItem> getItineraryItems(Long tripId) {


        if (itineraryRepository.findByTrip_Id(tripId).isEmpty()) {
            throw new CodedStatusException(HttpStatus.NOT_FOUND, "ITINERARY_NOT_FOUND", "Itinerary not found for this trip");
        }

        return itineraryItemRepository
                .findByItinerary_Trip_IdOrderByStartDateTime(tripId);
    }

    public ItineraryItem updateItineraryItem(
            Long tripId,
            Long itemId,
            Long activityId,
            Long reservationId,
            ItineraryItem updatedItem
    ) {

        ItineraryItem existingItem =
                itineraryItemRepository
                        .findByIdAndItinerary_Trip_Id(itemId, tripId)
                        .orElseThrow(() ->
                                new CodedStatusException(HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND", "Itinerary item not found")
                        );

        if (activityId != null && reservationId != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Itinerary item cannot reference both an activity and a reservation"
            );
        }

        if (updatedItem.getEndDateTime() != null
                && updatedItem.getEndDateTime().isBefore(updatedItem.getStartDateTime())) {

            throw new CodedStatusException(HttpStatus.BAD_REQUEST, "END_BEFORE_START", REASON_END_BEFORE_START);
        }
        // Refuse a bad zone name before anything on the item is changed.
        String newTimeZone = checkedTimeZone(updatedItem.getTimeZone());
        if(existingItem.getReservation()!=null && existingItem.getReservation().getConfirmedExtraction()!=null)
            throw new CodedStatusException(
                    HttpStatus.CONFLICT, "DOCUMENT_LINKED",
                    "Document-linked itinerary facts require the booking correction/amendment workflow.");

        Trip trip = existingItem.getItinerary().getTrip();

        validateWithinTripDates(trip, updatedItem.getStartDateTime(), updatedItem.getEndDateTime());
        sharedPlanChanges.changing(existingItem);

        if (activityId != null) {

            Activity activity = activityRepository.findById(activityId)
                    .orElseThrow(() ->
                            new ResponseStatusException(
                                    HttpStatus.NOT_FOUND,
                                    "Activity not found"
                            )
                    );

            if (!activity.getTrip().getId().equals(tripId)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Activity does not belong to this trip"
                );
            }

            existingItem.setActivity(activity);
            existingItem.setReservation(null);
        }

        if (reservationId != null) {

            Reservation reservation = reservationRepository.findById(reservationId)
                    .orElseThrow(() ->
                            new ResponseStatusException(
                                    HttpStatus.NOT_FOUND,
                                    "Reservation not found"
                            )
                    );

            if (!reservation.getTrip().getId().equals(tripId)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Reservation does not belong to this trip"
                );
            }

            if(reservation.getConfirmedExtraction()!=null && (!Objects.equals(updatedItem.getStartDateTime(),reservation.getStartDateTime())
                    || !Objects.equals(updatedItem.getEndDateTime(),reservation.getEndDateTime())))
                throw new CodedStatusException(
                        HttpStatus.CONFLICT, "DOCUMENT_LINKED",
                        "Document-linked itinerary timing must match the authoritative booking.");
            existingItem.setReservation(reservation);
            existingItem.setActivity(null);
        }

        existingItem.setTitle(updatedItem.getTitle());
        existingItem.setStartDateTime(updatedItem.getStartDateTime());
        existingItem.setEndDateTime(updatedItem.getEndDateTime());
        // An older client that does not send a zone must not wipe the one already saved, so only a given zone is changed.
        if (newTimeZone != null)
            existingItem.setTimeZone(newTimeZone);

        ItineraryItem savedItem = itineraryItemRepository.save(existingItem);


        itineraryConflictService.reconcileConflictsForItem(tripId, savedItem.getId());

        return savedItem;
    }

    static boolean isDocumentLinked(ItineraryItem item) {
        return item.getReservation() != null && item.getReservation().getConfirmedExtraction() != null;
    }

    ItineraryItem updateItineraryItemTimes(
            Long tripId,
            ItineraryItem item,
            LocalDateTime startDateTime,
            LocalDateTime endDateTime
    ) {

        if(isDocumentLinked(item))
            throw new CodedStatusException(
                    HttpStatus.CONFLICT, "DOCUMENT_LINKED",
                    "Document-linked itinerary timing requires the booking correction/amendment workflow.");
        sharedPlanChanges.changing(item);
        item.setStartDateTime(startDateTime);
        item.setEndDateTime(endDateTime);

        ItineraryItem savedItem =
                itineraryItemRepository.save(item);

        itineraryConflictService.reconcileConflictsForItem(
                tripId,
                savedItem.getId()
        );

        return savedItem;
    }

    public void deleteItineraryItem(Long tripId, Long itemId) {

        ItineraryItem existingItem =
                itineraryItemRepository
                        .findByIdAndItinerary_Trip_Id(itemId, tripId)
                        .orElseThrow(() ->
                                new CodedStatusException(HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND", "Itinerary item not found")
                        );

        sharedPlanChanges.changing(existingItem);
        participantRepository.deleteAll(participantRepository.findByItineraryItem_Id(itemId));
        itineraryConflictService.deleteConflictsForItem(itemId);
        itineraryItemRepository.delete(existingItem);
    }

    /** Same place ID, or else same title and source, at the same time for the same people. */
    static boolean sameItem(ItineraryItem existing, Activity existingActivity, Activity requestedActivity,
            CreateItineraryItemRequest request, boolean sameSource) {
        String existingPlace = existingActivity == null ? null : existingActivity.getGooglePlaceId();
        String requestedPlace = requestedActivity == null ? null : requestedActivity.getGooglePlaceId();
        if (existingPlace != null && requestedPlace != null) return existingPlace.equals(requestedPlace);
        return sameSource && normalizeTitle(existing.getTitle()).equals(normalizeTitle(request.getTitle()));
    }

    private static String normalizeTitle(String title) {
        return title
                .trim()
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
    }

    private boolean exactDuplicateExists(
            Trip trip,
            CreateItineraryItemRequest request,
            Activity requestedActivity,
            List<Long> participantIds
    ) {
        List<ItineraryItem> candidates =
                itineraryItemRepository
                        .findByItinerary_Trip_IdAndStartDateTimeAndEndDateTime(
                                trip.getId(),
                                request.getStartDateTime(),
                                request.getEndDateTime()
                        );

        Set<Long> requestedParticipantIds;

        if (trip.getTripType() == TripType.SOLO) {
            Long ownerId = tripMemberRepository.findByTrip_Id(trip.getId())
                    .stream()
                    .filter(member -> member.getRole() == TripMemberRole.OWNER)
                    .map(TripMember::getId)
                    .findFirst()
                    .orElseThrow(() ->
                            new IllegalStateException(
                                    "Solo trip does not have an owner"
                            )
                    );

            requestedParticipantIds = Set.of(ownerId);
        } else {
            requestedParticipantIds = new HashSet<>(participantIds);
        }

        for (ItineraryItem existingItem : candidates) {

            Activity existingActivity = existingItem.getActivity();

            Long existingReservationId =
                    existingItem.getReservation() != null
                            ? existingItem.getReservation().getId()
                            : null;

            boolean sameSource =
                    Objects.equals(
                            existingActivity != null ? existingActivity.getId() : null,
                            request.getActivityId()
                    )
                            && Objects.equals(
                            existingReservationId,
                            request.getReservationId()
                    );

            boolean duplicate = sameItem(existingItem, existingActivity, requestedActivity, request, sameSource);

            Set<Long> existingParticipantIds =
                    participantRepository
                            .findByItineraryItem_Id(existingItem.getId())
                            .stream()
                            .map(participant ->
                                    participant.getTripMember().getId()
                            )
                            .collect(Collectors.toSet());

            if (duplicate
                    && existingParticipantIds.equals(requestedParticipantIds)) {
                return true;
            }
        }

        return false;
    }

    void validateWithinTripDates(
            Trip trip,
            LocalDateTime startDateTime,
            LocalDateTime endDateTime
    ) {

        if (startDateTime.toLocalDate().isBefore(trip.getStartDate())
                || startDateTime.toLocalDate().isAfter(trip.getEndDate())
                || (endDateTime != null && endDateTime.toLocalDate().isAfter(trip.getEndDate()))) {

            throw new CodedStatusException(HttpStatus.BAD_REQUEST, "OUTSIDE_TRIP_DATES", "Itinerary item must be within trip dates");
        }
    }

}
