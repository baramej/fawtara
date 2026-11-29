package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "clients")
@Data
public class Client {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "client_id", nullable = false, unique = true)
    private String clientId;

    @Column(name = "company_name", nullable = false)
    private String companyName;

    @Column(name = "company_name_ar")
    private String companyNameAr;

    @Column(name = "cr_number", nullable = false, unique = true)
    private String crNumber;

    @Column(name = "vatin", nullable = false, unique = true)
    private String vatin;

    @Column(name = "participant_scheme")
    private String participantScheme = "0230";

    @Column(name = "participant_id", nullable = false, unique = true)
    private String participantId;

    @Column(name = "contact_email", nullable = false)
    private String contactEmail;

    @Column(name = "contact_phone")
    private String contactPhone;

    @Column(name = "contact_name")
    private String contactName;

    @Column(name = "status", nullable = false)
    private String status = "ACTIVE";

    @Column(name = "smp_registered", nullable = false)
    private Boolean smpRegistered = false;

    @Column(name = "smp_registered_at")
    private LocalDateTime smpRegisteredAt;

    @CreationTimestamp
    @Column(name = "onboarded_at", nullable = false, updatable = false)
    private LocalDateTime onboardedAt;

    @Column(name = "onboarded_by")
    private String onboardedBy;

    @Column(name = "notes")
    private String notes;

    /** Phase 4.2 — how received invoices reach this client: API (pull) / WEBHOOK / ODOO */
    @Column(name = "inbound_delivery_mode", nullable = false)
    private String inboundDeliveryMode = "API";

    @Column(name = "inbound_webhook_url")
    private String inboundWebhookUrl;

    // ── Phase 4.4 — buyer data for self-billed import documents (IBR-019 / IBR-153) ──
    @Column(name = "address_street")            private String addressStreet;
    @Column(name = "address_additional_street") private String addressAdditionalStreet;
    @Column(name = "address_city")              private String addressCity;
    @Column(name = "address_postal_zone")       private String addressPostalZone;
    @Column(name = "address_line")              private String addressLine;
    @Column(name = "importer_customs_id")       private String importerCustomsId;

    /** HMAC secret for X-Fawtara-Signature (encrypted at rest in Phase 6/11) */
    @Column(name = "inbound_webhook_secret")
    private String inboundWebhookSecret;

    /** TDD ReceivingParty (C6) for this taxpayer — null = environment default */
    @Column(name = "tax_authority_id")
    private String taxAuthorityId;
}