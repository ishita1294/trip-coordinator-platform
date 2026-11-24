package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** A Google place ID an assistant answer referred to. Only the ID is kept, never Google's content. */
@Entity @Table(name="ai_message_places")
@org.hibernate.annotations.Immutable
public class AIMessagePlace {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="message_id",nullable=false,updatable=false)
    @OnDelete(action=OnDeleteAction.CASCADE) private AIMessage message;
    @Column(name="place_position",nullable=false,updatable=false) private int position;
    @Column(nullable=false,updatable=false) private String placeId;
    protected AIMessagePlace() {}
    public AIMessagePlace(AIMessage message,int position,String placeId){
        this.message=message;this.position=position;this.placeId=placeId;
    }
    public Long getMessageId(){return message.getId();}
    public String getPlaceId(){return placeId;}
}
