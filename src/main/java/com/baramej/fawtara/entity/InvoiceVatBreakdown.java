package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

/**
 * Maps to the invoice_vat_breakdown table.
 * IBG-23 — VAT BREAKDOWN (cardinality 1..n per invoice)
 *
 * One row per VAT category used in the invoice.
 * Example: an invoice with S and Z lines has two rows here.
 *
 * Calculated entirely by C2 — never sent by the client.
 */
@Entity
@Table(name = "invoice_vat_breakdown")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InvoiceVatBreakdown {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Foreign key to invoices.invoice_uuid */
    @Column(name = "invoice_uuid", nullable = false)
    private String invoiceUuid;

    /** IBT-118 — VAT category code */
    @Column(name = "vat_category_code", nullable = false)
    private String vatCategoryCode;

    /** IBT-119 — VAT rate */
    @Column(name = "vat_rate", precision = 5, scale = 2)
    private BigDecimal vatRate;

    /** IBT-116 — Sum of all taxable amounts for this category */
    @Column(name = "taxable_amount", nullable = false, precision = 18, scale = 3)
    private BigDecimal taxableAmount;

    /** IBT-117 — Total VAT amount for this category */
    @Column(name = "tax_amount", nullable = false, precision = 18, scale = 3)
    private BigDecimal taxAmount;

    /** IBT-120 — Exemption reason text */
    @Column(name = "exemption_reason_text", columnDefinition = "TEXT")
    private String exemptionReasonText;

    /** IBT-121 — Exemption reason code */
    @Column(name = "exemption_reason_code")
    private String exemptionReasonCode;
}