package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.model.Activity;
import com.ishita.tripcoordinatorplatform.model.ActivityStatus;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemFlexibility;
import com.ishita.tripcoordinatorplatform.request.CreateItineraryItemRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** Adds a plan the group agreed on to the itinerary. */
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Service
public class SharedPlanService {

    /** The destination and note are only used when there is a place. No participant IDs means every member. */
    public record SharedPlan(String title, LocalDateTime startDateTime, LocalDateTime endDateTime, String timeZone,
                             String placeId, Long destinationId, String note, List<Long> participantIds) {
    }

    private final ItineraryItemService itemService;
    private final ActivityService activities;

    public SharedPlanService(ItineraryItemService itemService, ActivityService activities) {
        this.itemService = itemService;
        this.activities = activities;
    }

    @Transactional
    public ItineraryItem add(Long tripId, SharedPlan plan) {
        CreateItineraryItemRequest item = new CreateItineraryItemRequest();
        item.setTitle(plan.title());
        item.setStartDateTime(plan.startDateTime());
        item.setEndDateTime(plan.endDateTime());
        item.setTimeZone(plan.timeZone());
        item.setFlexibility(ItineraryItemFlexibility.FLEXIBLE);
        item.setParticipantIds(plan.participantIds());
        if (plan.placeId() != null) {
            Activity activity = ExplorePlanService.newStopActivity(plan.placeId());
            activity.setDescription(plan.note());
            Activity saved = activities.createActivity(tripId, plan.destinationId(), activity);
            saved.setStatus(ActivityStatus.PLANNED);
            item.setActivityId(saved.getId());
        }
        return itemService.createWithoutUpdate(tripId, item);
    }
}
