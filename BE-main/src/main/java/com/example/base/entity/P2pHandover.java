package com.example.base.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.OffsetDateTime;
import java.util.UUID;
@Entity @Table(name="p2p_handover") @Getter @NoArgsConstructor(access=AccessLevel.PROTECTED)
public class P2pHandover {
    public static final long CONFIRMATION_DAYS = 7;
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="handover_id") private Long id;
    @Column(name="claim_id",nullable=false) private long claimId;
    @Column(nullable=false,length=32) private String status="WAITING_CONFIRMATION";
    @Column(name="recorded_by",nullable=false) private long recordedBy;
    @Column(name="recorded_at",nullable=false) private OffsetDateTime recordedAt;
    @Column(columnDefinition="text") private String note;
    @Column(name="confirmed_by") private Long confirmedBy;
    @Column(name="confirmed_at") private OffsetDateTime confirmedAt;
    @Column(name="confirmation_due_at") private OffsetDateTime confirmationDueAt;
    @Column(name="auto_completed_at") private OffsetDateTime autoCompletedAt;
    @Column(name="client_request_id",nullable=false) private UUID clientRequestId;
    @Column(name="request_hash",nullable=false,length=64) private String requestHash;
    @Column(name="created_at",nullable=false) private OffsetDateTime createdAt;
    @Column(name="updated_at",nullable=false) private OffsetDateTime updatedAt;
    @Version private long version;
    public P2pHandover(long claim,long actor,String note,UUID request,String hash) {
        claimId=claim; recordedBy=actor; this.note=note; clientRequestId=request;requestHash=hash;
        recordedAt = OffsetDateTime.now();
        confirmationDueAt = recordedAt.plusDays(CONFIRMATION_DAYS);
    }
    @PrePersist void create() {
        createdAt=updatedAt=recordedAt;
    }
    @PreUpdate void update() {updatedAt=OffsetDateTime.now();}
    public void confirm(long actor) {status="COMPLETED";confirmedBy=actor;confirmedAt=OffsetDateTime.now();}
    public void completeAutomatically() {
        status = "COMPLETED";
        confirmedAt = autoCompletedAt = OffsetDateTime.now();
    }
    public void reportIssue() {status="DISPUTED";}
}
