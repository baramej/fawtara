package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "received_documents")
@DynamicUpdate
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ReceivedDocument {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "received_uuid", nullable = false, unique = true) private String receivedUuid;
    @Column(name = "client_id")   private String clientId;
    @Column(name = "environment", nullable = false)
    @Builder.Default private String environment = "PRODUCTION";

    @Column(name = "sbdh_instance_id", nullable = false, unique = true) private String sbdhInstanceId;
    @Column(name = "as4_message_id")      private String as4MessageId;
    @Column(name = "sender_participant")  private String senderParticipant;
    @Column(name = "receiver_participant") private String receiverParticipant;
    @Column(name = "receiver_scheme")     private String receiverScheme;
    @Column(name = "receiver_value")      private String receiverValue;
    @Column(name = "document_type_id")    private String documentTypeId;
    @Column(name = "doc_kind", nullable = false) private String docKind;
    @Column(name = "self_billing", nullable = false)
    @Builder.Default private Boolean selfBilling = false;
    @Column(name = "sender_ap")           private String senderAp;
    @Column(name = "sender_ap_cert", columnDefinition = "TEXT") private String senderApCert;
    @Column(name = "mls_to_scheme")       private String mlsToScheme;
    @Column(name = "mls_to_participant")  private String mlsToParticipant;
    @Column(name = "mls_to_spid")         private String mlsToSpid;
    @Column(name = "payload_key")         private String payloadKey;
    @Column(name = "sbd_key")             private String sbdKey;
    @Column(name = "payload_sha256")      private String payloadSha256;

    @Column(name = "invoice_number")    private String invoiceNumber;
    @Column(name = "invoice_type_code") private String invoiceTypeCode;
    @Column(name = "invoice_uuid_v5")   private String invoiceUuidV5;
    @Column(name = "declared_uuid")     private String declaredUuid;
    @Column(name = "issue_date")        private LocalDate issueDate;
    @Column(name = "currency_code")     private String currencyCode;
    @Column(name = "seller_vatin")      private String sellerVatin;
    @Column(name = "seller_name")       private String sellerName;
    @Column(name = "buyer_vatin")       private String buyerVatin;
    @Column(name = "buyer_name")        private String buyerName;
    @Column(name = "total_excl_tax", precision = 18, scale = 3) private BigDecimal totalExclTax;
    @Column(name = "total_tax",      precision = 18, scale = 3) private BigDecimal totalTax;
    @Column(name = "total_incl_tax", precision = 18, scale = 3) private BigDecimal totalInclTax;

    @Column(name = "status", nullable = false)
    @Builder.Default private String status = "RECEIVED";
    @Column(name = "delivery_channel")    private String deliveryChannel;
    @Column(name = "delivered_at")        private LocalDateTime deliveredAt;
    @Column(name = "mls_code")            private String mlsCode;
    @Column(name = "mls_sent_at")         private LocalDateTime mlsSentAt;
    @Column(name = "mls_transmission_id") private String mlsTransmissionId;
    @Column(name = "tax_status", nullable = false)
    @Builder.Default private String taxStatus = "PENDING";
    @Column(name = "tdd_uuid")            private String tddUuid;

    @Column(name = "business_status", nullable = false)
    @Builder.Default private String businessStatus = "NEW";
    @Column(name = "business_note", columnDefinition = "TEXT") private String businessNote;
    @Column(name = "business_updated_at") private LocalDateTime businessUpdatedAt;

    @Column(name = "business_reason_code") private String businessReasonCode;

    // ── Delivery to C4 (Step 4.2) ──
    @Column(name = "delivery_attempts", nullable = false)
    @Builder.Default private Integer deliveryAttempts = 0;
    @Column(name = "next_delivery_at")      private LocalDateTime nextDeliveryAt;
    @Column(name = "delivery_deadline")     private LocalDateTime deliveryDeadline;
    @Column(name = "delivery_confirmed_at") private LocalDateTime deliveryConfirmedAt;
    @Column(name = "delivery_ref")          private String deliveryRef;
    @Column(name = "last_push_error", columnDefinition = "TEXT") private String lastPushError;

    // ── Imports (Step 4.4) ──
    @Column(name = "source", nullable = false)
    @Builder.Default private String source = "PEPPOL";
    @Column(name = "is_import", nullable = false)
    @Builder.Default private Boolean isImport = false;
    @Column(name = "import_type")        private String importType;
    @Column(name = "import_status")      private String importStatus;
    @Column(name = "import_details", columnDefinition = "TEXT") private String importDetails;
    @Column(name = "sb_number")          private String sbNumber;
    @Column(name = "sb_uuid_v5")         private String sbUuidV5;
    @Column(name = "sb_payload_key")     private String sbPayloadKey;
    @Column(name = "sb_tax_amount", precision = 18, scale = 3)     private BigDecimal sbTaxAmount;
    @Column(name = "sb_total_incl_tax", precision = 18, scale = 3) private BigDecimal sbTotalInclTax;
    @Column(name = "tdd_revision")       private String tddRevision;
    @Column(name = "original_attachment_key") private String originalAttachmentKey;

    @Column(name = "error_detail", columnDefinition = "TEXT") private String errorDetail;
    @Column(name = "received_at", nullable = false) private LocalDateTime receivedAt;
    @Column(name = "created_at", nullable = false)  private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false)  private LocalDateTime updatedAt;

    @PrePersist void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
        if (receivedAt == null) receivedAt = createdAt;
    }
    @PreUpdate void onUpdate() { updatedAt = LocalDateTime.now(); }
}