package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "relationship_requests")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class RelationshipRequest {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "request_id", nullable = false, unique = true) private String requestId;
    @Column(name = "client_id")                     private String clientId;
    @Column(name = "vatin", nullable = false)        private String vatin;
    @Column(name = "company_name")                  private String companyName;
    @Column(name = "request_type", nullable = false) private String requestType;

    @Column(name = "status", nullable = false)
    @Builder.Default private String status = "OPEN";

    @Column(name = "portal_reference") private String portalReference;
    @Column(name = "received_at", nullable = false) private LocalDateTime receivedAt;
    @Column(name = "accepted_at")  private LocalDateTime acceptedAt;
    @Column(name = "due_at")       private LocalDateTime dueAt;
    @Column(name = "completed_at") private LocalDateTime completedAt;
    @Column(name = "warned_at")    private LocalDateTime warnedAt;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "created_by") private String createdBy;
    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;

    @PrePersist void onCreate() { createdAt = updatedAt = LocalDateTime.now(); }
    @PreUpdate  void onUpdate() { updatedAt = LocalDateTime.now(); }
}