package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "client_smp_registrations")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ClientSmpRegistration {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "client_id", nullable = false)        private String clientId;
    @Column(name = "document_type", nullable = false)    private String documentType;
    @Column(name = "document_type_id", nullable = false) private String documentTypeId;
    @Column(name = "process_id", nullable = false)       private String processId;

    @Column(name = "status", nullable = false)
    @Builder.Default private String status = "PENDING";

    @Column(name = "last_http_status") private Integer lastHttpStatus;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "registered_at") private LocalDateTime registeredAt;
    @Column(name = "removed_at")    private LocalDateTime removedAt;
    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;

    @PrePersist void onCreate() { createdAt = updatedAt = LocalDateTime.now(); }
    @PreUpdate  void onUpdate() { updatedAt = LocalDateTime.now(); }
}