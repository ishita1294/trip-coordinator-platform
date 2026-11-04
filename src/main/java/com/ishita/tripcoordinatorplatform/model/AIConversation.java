package com.ishita.tripcoordinatorplatform.model;

import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A private conversation belonging to one user, with an optional initial trip. */
@Entity @Table(name="ai_conversations")
public class AIConversation {
    @Id private UUID id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="owner_id",nullable=false,updatable=false) private User owner;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="trip_id",updatable=false) private Trip trip;
    @Column(nullable=false,updatable=false) private Instant createdAt;
    @Column(nullable=false) private Instant updatedAt;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="context_json",columnDefinition="jsonb",nullable=false) private ConversationContext context;
    @Column(nullable=false) private long lastSequence;
    private UUID activeTurnId;
    @Version @Column(nullable=false) private long version;
    protected AIConversation() {}
    public AIConversation(User owner,Trip trip,ConversationContext context){
        id=UUID.randomUUID();this.owner=owner;this.trip=trip;this.context=context;createdAt=Instant.now();updatedAt=createdAt;
    }
    public Long getOwnerId(){return owner.getId();}
    public Long getInitialTripId(){return trip==null?null:trip.getId();}
    public UUID getId(){return id;}
    public long getVersion(){return version;}
    public Instant getCreatedAt(){return createdAt;}
    public Instant getUpdatedAt(){return updatedAt;}
    public ConversationContext getContext(){return context;}
    public UUID getActiveTurnId(){return activeTurnId;}
    public void setActiveTurnId(UUID value){activeTurnId=value;}
    public long allocateSequence(){touch();return ++lastSequence;}
    public void changeContext(ConversationContext context){this.context=context;touch();}
    private void touch(){var now=Instant.now();updatedAt=now.isAfter(updatedAt)?now:updatedAt.plusNanos(1000);}
}
