package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;
import java.time.Instant;

/** One immutable message. Sequence, not timestamp, defines its place in the conversation. */
@Entity @Table(name="ai_messages",uniqueConstraints=@UniqueConstraint(columnNames={"conversation_id","sequence_number"}))
@org.hibernate.annotations.Immutable
public class AIMessage {
    public enum Role { USER, ASSISTANT }
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="conversation_id",nullable=false,
            updatable=false) private AIConversation conversation;
    @Column(name="sequence_number",nullable=false,updatable=false) private long sequence;
    @Enumerated(EnumType.STRING) @Column(nullable=false,updatable=false) private Role role;
    @Column(nullable=false,updatable=false,columnDefinition="text") private String content;
    @Column(nullable=false,updatable=false) private Instant createdAt;
    @Column(name="places_window_id",updatable=false,length=200) private String placesWindowId;
    protected AIMessage() {}
    public AIMessage(AIConversation conversation,long sequence,Role role,String content){
        this(conversation,sequence,role,content,null);
    }
    public AIMessage(AIConversation conversation,long sequence,Role role,String content,String placesWindowId){
        this.conversation=conversation;this.sequence=sequence;this.role=role;this.content=content;createdAt=Instant.now();
        this.placesWindowId=placesWindowId;
    }
    public Long getId(){return id;}
    public long getSequence(){return sequence;}
    public Role getRole(){return role;}
    public String getContent(){return content;}
    public Instant getCreatedAt(){return createdAt;}
    public String getPlacesWindowId(){return placesWindowId;}
}
