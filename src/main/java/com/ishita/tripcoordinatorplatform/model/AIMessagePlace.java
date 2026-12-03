package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

@Entity
@Table(name = "ai_message_places")
@Immutable
public class AIMessagePlace {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "message_id", nullable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private AIMessage message;

    @Column(name = "place_position", nullable = false, updatable = false)
    private int position;

    @Column(nullable = false, updatable = false)
    private String placeId;

    @Column(updatable = false)
    private Integer visitMinutes;

    protected AIMessagePlace() {}

    public AIMessagePlace(AIMessage message, int position, String placeId, Integer visitMinutes) {
        this.message = message;
        this.position = position;
        this.placeId = placeId;
        this.visitMinutes = visitMinutes;
    }

    public Long getMessageId() {
        return message.getId();
    }

    public String getPlaceId() {
        return placeId;
    }

    public Integer getVisitMinutes() {
        return visitMinutes;
    }
}
