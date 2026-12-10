package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.service.FreeTogetherService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class FreeTogetherController {

    private final FreeTogetherService freeTogether;
    private final CurrentUser currentUser;

    public FreeTogetherController(FreeTogetherService freeTogether, CurrentUser currentUser) {
        this.freeTogether = freeTogether;
        this.currentUser = currentUser;
    }

    @GetMapping("/trips/{tripId}/free-together")
    public List<FreeTogetherService.Day> freeTogether(@PathVariable Long tripId) {
        return freeTogether.forTrip(currentUser.require().getId(), tripId, Instant.now());
    }
}
