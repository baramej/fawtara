package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "transmissions")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class Transmission {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** SBDH DocumentIdentification/InstanceIdentifier — fresh UUIDv4 per send */
    @Column(name = "transmission_id", nullable = false, unique = true)
    private String transmissionId;

    @Column(name = "invoice_uuid")   private String invoiceUuid;
    @Column(name = "received_uuid") private String receivedUuid;
    @Column(name = "client_id")      private String clientId;
    @Column(name = "environment")    private String environment;
    @Column(name = "direction", nullable = false) private String direction;
    @Column(name = "doc_kind",  nullable = false) private String docKind;
    @Column(name = "tdd_type")       private String tddType;
    @Column(name = "sender_id")      private String senderId;
    @Column(name = "receiver_id")    private String receiverId;
    @Column(name = "counterpart_ap") private String counterpartAp;
    @Column(name = "document_type_id") private String documentTypeId;
    @Column(name = "process_id")     private String processId;
    @Column(name = "endpoint_url")   private String endpointUrl;
    @Column(name = "as4_message_id") private String as4MessageId;

    @Column(name = "attempt", nullable = false)
    @Builder.Default private Integer attempt = 1;

    @Column(name = "status", nullable = false)
    @Builder.Default private String status = "PENDING";

    @Column(name = "mls_code")        private String mlsCode;
    @Column(name = "mls_id")          private String mlsId;
    @Column(name = "mls_received_at") private LocalDateTime mlsReceivedAt;
    @Column(name = "mls_due_at")      private LocalDateTime mlsDueAt;

    @Column(name = "error_detail", columnDefinition = "TEXT")
    private String errorDetail;

    @Column(name = "payload_sha256") private String payloadSha256;
    @Column(name = "payload_key")    private String payloadKey;

    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "sent_at")                      private LocalDateTime sentAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;

    @PrePersist void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
        if (environment == null) environment = "PRODUCTION";
    }
    @PreUpdate void onUpdate() { updatedAt = LocalDateTime.now(); }
}