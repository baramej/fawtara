package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "invoices")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Invoice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "invoice_uuid", nullable = false, unique = true)
    private String invoiceUuid;

    @Column(name = "invoice_number", nullable = false)
    private String invoiceNumber;

    @Column(name = "company_vatin", nullable = false)
    private String companyVatin;

    @Column(name = "seller_name", nullable = false)
    private String sellerName;

    @Column(name = "seller_vatin", nullable = false)
    private String sellerVatin;

    @Column(name = "buyer_vatin")
    private String buyerVatin;

    @Column(name = "buyer_name")
    private String buyerName;

    @Column(name = "invoice_type_code", nullable = false)
    private String invoiceTypeCode;

    @Column(name = "issue_date", nullable = false)
    private LocalDate issueDate;

    @Column(name = "total_amount_with_tax", nullable = false)
    private BigDecimal totalAmountWithTax;

    @Column(name = "total_tax_amount", nullable = false)
    private BigDecimal totalTaxAmount;

    @Column(name = "tax_category", nullable = false)
    private String taxCategory;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "clearance_id")
    private String clearanceId;

    @Column(name = "error_detail")
    private String errorDetail;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        if (status == null) status = "QUEUED";
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}