package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.request.CreateTripPollRequest;
import com.ishita.tripcoordinatorplatform.response.TripPollResponse;
import com.ishita.tripcoordinatorplatform.service.TripPollService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class TripPollController {

    public record VoteRequest(Long optionId, Boolean none) {
    }

    public record PickRequest(@NotNull Long optionId) {
    }

    private final TripPollService pollService;
    private final CurrentUser currentUser;

    public TripPollController(TripPollService pollService, CurrentUser currentUser) {
        this.pollService = pollService;
        this.currentUser = currentUser;
    }

    @GetMapping("/trips/{tripId}/polls")
    public List<TripPollResponse> list(@PathVariable Long tripId) {
        return pollService.list(currentUser.require().getId(), tripId);
    }

    @GetMapping("/trips/{tripId}/polls/{pollId}")
    public TripPollResponse get(@PathVariable Long tripId, @PathVariable Long pollId) {
        return pollService.get(currentUser.require().getId(), tripId, pollId);
    }

    @PostMapping("/trips/{tripId}/polls")
    public TripPollResponse create(@PathVariable Long tripId, @Valid @RequestBody CreateTripPollRequest request) {
        return pollService.create(currentUser.require().getId(), tripId, request);
    }

    @PutMapping("/trips/{tripId}/polls/{pollId}/vote")
    public TripPollResponse vote(@PathVariable Long tripId, @PathVariable Long pollId, @RequestBody VoteRequest request) {
        return pollService.vote(currentUser.require().getId(), tripId, pollId, request.optionId(),
                Boolean.TRUE.equals(request.none()));
    }

    @PostMapping("/trips/{tripId}/polls/{pollId}/close")
    public TripPollResponse close(@PathVariable Long tripId, @PathVariable Long pollId) {
        return pollService.close(currentUser.require().getId(), tripId, pollId);
    }

    @PostMapping("/trips/{tripId}/polls/{pollId}/pick")
    public TripPollResponse pick(@PathVariable Long tripId, @PathVariable Long pollId, @Valid @RequestBody PickRequest request) {
        return pollService.pick(currentUser.require().getId(), tripId, pollId, request.optionId());
    }

    @PostMapping("/trips/{tripId}/polls/{pollId}/join")
    public TripPollResponse join(@PathVariable Long tripId, @PathVariable Long pollId) {
        return pollService.join(currentUser.require().getId(), tripId, pollId);
    }
}
