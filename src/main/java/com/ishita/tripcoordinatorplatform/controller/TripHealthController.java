package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CoreTripOperations;
import com.ishita.tripcoordinatorplatform.service.HomeBaseService;
import com.ishita.tripcoordinatorplatform.service.TripHealthService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Serves the trip health report. Non-members get "not found" like every other trip endpoint. */
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class TripHealthController {

    private final CoreTripOperations authorization;
    private final TripHealthService health;
    private final HomeBaseService homeBase;

    public TripHealthController(CoreTripOperations authorization, TripHealthService health, HomeBaseService homeBase) {
        this.authorization = authorization;
        this.health = health;
        this.homeBase = homeBase;
    }

    /** Where Explore can start from on this day when nothing is booked: that night's hotel, else the trip destination. */
    @GetMapping("/trips/{tripId}/home-base")
    public HomeBaseService.HomeBase homeBase(@PathVariable Long tripId,
            @org.springframework.web.bind.annotation.RequestParam @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate date) {
        return authorization.read(tripId, () -> homeBase.forDay(tripId, date));
    }

    /** The problems found in this trip, each with a plain message and what to do about it. */
    @GetMapping("/trips/{tripId}/health")
    public TripHealthService.Report tripHealth(@PathVariable Long tripId) {
        return authorization.read(tripId, () -> health.report(tripId));
    }
}
