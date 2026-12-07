package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.model.ProposalVote;
import com.ishita.tripcoordinatorplatform.request.CreateTripProposalRequest;
import com.ishita.tripcoordinatorplatform.response.TripProposalResponse;
import com.ishita.tripcoordinatorplatform.service.TripProposalService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestController
public class TripProposalController {

    public record VoteRequest(@NotNull ProposalVote vote) {
    }

    private final TripProposalService proposalService;
    private final CurrentUser currentUser;

    public TripProposalController(TripProposalService proposalService, CurrentUser currentUser) {
        this.proposalService = proposalService;
        this.currentUser = currentUser;
    }

    @GetMapping("/trips/{tripId}/proposals")
    public List<TripProposalResponse> list(@PathVariable Long tripId) {
        return proposalService.list(currentUser.require().getId(), tripId);
    }

    @PostMapping("/trips/{tripId}/proposals")
    public TripProposalResponse propose(@PathVariable Long tripId, @Valid @RequestBody CreateTripProposalRequest request) {
        return proposalService.propose(currentUser.require().getId(), tripId, request);
    }

    @PutMapping("/trips/{tripId}/proposals/{proposalId}/vote")
    public TripProposalResponse vote(@PathVariable Long tripId, @PathVariable Long proposalId,
                                     @Valid @RequestBody VoteRequest request) {
        return proposalService.vote(currentUser.require().getId(), tripId, proposalId, request.vote());
    }

    @PostMapping("/trips/{tripId}/proposals/{proposalId}/withdraw")
    public TripProposalResponse withdraw(@PathVariable Long tripId, @PathVariable Long proposalId) {
        return proposalService.withdraw(currentUser.require().getId(), tripId, proposalId);
    }

    @PostMapping("/trips/{tripId}/proposals/{proposalId}/agree")
    public TripProposalResponse agree(@PathVariable Long tripId, @PathVariable Long proposalId) {
        return proposalService.agree(currentUser.require().getId(), tripId, proposalId);
    }

    @PostMapping("/trips/{tripId}/proposals/{proposalId}/decline")
    public TripProposalResponse decline(@PathVariable Long tripId, @PathVariable Long proposalId) {
        return proposalService.decline(currentUser.require().getId(), tripId, proposalId);
    }
}
