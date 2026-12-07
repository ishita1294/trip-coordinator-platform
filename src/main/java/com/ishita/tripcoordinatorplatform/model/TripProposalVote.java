package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;

@Entity
@Table(name = "trip_proposal_votes", uniqueConstraints = @UniqueConstraint(columnNames = {"proposal_id", "trip_member_id"}))
public class TripProposalVote {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "proposal_id", nullable = false)
    private TripProposal proposal;

    @ManyToOne
    @JoinColumn(name = "trip_member_id", nullable = false)
    private TripMember tripMember;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ProposalVote vote;

    public TripProposalVote() {
    }

    public TripProposalVote(TripProposal proposal, TripMember tripMember, ProposalVote vote) {
        this.proposal = proposal;
        this.tripMember = tripMember;
        this.vote = vote;
    }

    public Long getId() {
        return id;
    }

    public TripProposal getProposal() {
        return proposal;
    }

    public TripMember getTripMember() {
        return tripMember;
    }

    public ProposalVote getVote() {
        return vote;
    }

    public void setVote(ProposalVote vote) {
        this.vote = vote;
    }
}
