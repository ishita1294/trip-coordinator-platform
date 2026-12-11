package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;

@Entity
@Table(name = "trip_poll_votes", uniqueConstraints = @UniqueConstraint(columnNames = {"poll_id", "trip_member_id"}))
public class TripPollVote {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "poll_id", nullable = false)
    private TripPoll poll;

    @ManyToOne
    @JoinColumn(name = "trip_member_id", nullable = false)
    private TripMember tripMember;

    // Null means "none of these work".
    @ManyToOne
    @JoinColumn(name = "option_id")
    private TripPollOption option;

    public TripPollVote() {
    }

    public TripPollVote(TripPoll poll, TripMember tripMember, TripPollOption option) {
        this.poll = poll;
        this.tripMember = tripMember;
        this.option = option;
    }

    public Long getId() {
        return id;
    }

    public TripPoll getPoll() {
        return poll;
    }

    public TripMember getTripMember() {
        return tripMember;
    }

    public TripPollOption getOption() {
        return option;
    }

    public void setOption(TripPollOption option) {
        this.option = option;
    }
}
