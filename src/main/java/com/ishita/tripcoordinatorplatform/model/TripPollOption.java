package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "trip_poll_options")
public class TripPollOption {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "poll_id", nullable = false)
    private TripPoll poll;

    @Column(name = "google_place_id", nullable = false)
    private String googlePlaceId;

    @Column(name = "start_date_time", nullable = false)
    private LocalDateTime startDateTime;

    @Column(name = "end_date_time", nullable = false)
    private LocalDateTime endDateTime;

    @Column(columnDefinition = "text")
    private String note;

    @Column(nullable = false)
    private boolean winner;

    public TripPollOption() {
    }

    public TripPollOption(TripPoll poll, String googlePlaceId, LocalDateTime startDateTime, LocalDateTime endDateTime, String note) {
        this.poll = poll;
        this.googlePlaceId = googlePlaceId;
        this.startDateTime = startDateTime;
        this.endDateTime = endDateTime;
        this.note = note;
    }

    public Long getId() {
        return id;
    }

    public TripPoll getPoll() {
        return poll;
    }

    public String getGooglePlaceId() {
        return googlePlaceId;
    }

    public LocalDateTime getStartDateTime() {
        return startDateTime;
    }

    public LocalDateTime getEndDateTime() {
        return endDateTime;
    }

    public String getNote() {
        return note;
    }

    public boolean isWinner() {
        return winner;
    }

    public void setWinner(boolean winner) {
        this.winner = winner;
    }
}
