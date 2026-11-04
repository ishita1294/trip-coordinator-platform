package com.ishita.tripcoordinatorplatform.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Tracks a submission by its request ID, status and saved message references. Retries reuse its
 * recorded outcome; model requests and tool results are not stored.
 */
@Entity @Table(name="ai_conversation_turns",uniqueConstraints=@UniqueConstraint(columnNames={"conversation_id","request_id"}))
public class AIConversationTurn {
    public enum Status { RUNNING, COMPLETED, FAILED, INTERRUPTED }
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="conversation_id",nullable=false,updatable=false) private AIConversation conversation;
    @Column(name="request_id",nullable=false,updatable=false) private UUID requestId;
    @Column(nullable=false,updatable=false,length=64) private String contentSha256;
    @Enumerated(EnumType.STRING) @Column(nullable=false) private Status status;
    @Column(nullable=false,updatable=false) private Instant createdAt;
    @Column(nullable=false,updatable=false) private Instant expiresAt;
    private Instant completedAt;
    @Column(nullable=false,updatable=false) private long userSequence;
    private Long assistantSequence;
    @Column(length=60) private String errorCode;
    protected AIConversationTurn() {}
    public AIConversationTurn(AIConversation conversation,UUID requestId,String hash,long userSequence){
        this(conversation,requestId,hash,userSequence,Instant.now());
    }
    public AIConversationTurn(AIConversation conversation,UUID requestId,String hash,long userSequence,Instant asOf){
        this.conversation=conversation;this.requestId=requestId;contentSha256=hash;this.userSequence=userSequence;
        // Match PostgreSQL timestamp precision so the first response and a later reload agree.
        createdAt=asOf.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        expiresAt=createdAt.plusSeconds(300);status=Status.RUNNING;
    }
    public UUID getRequestId(){return requestId;}
    public String getContentSha256(){return contentSha256;}
    public Status getStatus(){return status;}
    public Instant getCreatedAt(){return createdAt;}
    public Instant getExpiresAt(){return expiresAt;}
    public Instant getCompletedAt(){return completedAt;}
    public long getUserSequence(){return userSequence;}
    public Long getAssistantSequence(){return assistantSequence;}
    public String getErrorCode(){return errorCode;}
    public void complete(long sequence){status=Status.COMPLETED;assistantSequence=sequence;completedAt=Instant.now();}
    public void fail(String code,boolean interrupted){status=interrupted?Status.INTERRUPTED:Status.FAILED;errorCode=code;completedAt=Instant.now();}
}
