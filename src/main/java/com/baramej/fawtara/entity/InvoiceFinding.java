package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "invoice_findings")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class InvoiceFinding {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "invoice_uuid", nullable = false) private String invoiceUuid;
    @Column(name = "transmission_id")                private String transmissionId;
    @Column(name = "source",   nullable = false)     private String source;
    @Column(name = "severity", nullable = false)     private String severity;
    @Column(name = "rule_id")                        private String ruleId;
    @Column(name = "status_reason_code")             private String statusReasonCode;

    @Column(name = "message", nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(name = "location") private String location;

    @Column(name = "active", nullable = false)
    @Builder.Default private Boolean active = true;

    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;

    @PrePersist void onCreate() { createdAt = LocalDateTime.now(); }
}