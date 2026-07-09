package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Maps to the invoice_lines table.
 * IBG-25 — INVOICE LINE (cardinality 1..n per invoice)
 *
 * Based on PINT OM Billing Process v1.0.0 — Semantic model (2026-04-22)
 */
@Entity
@Table(name = "invoice_lines")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InvoiceLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Foreign key to invoices.invoice_uuid */
    @Column(name = "invoice_uuid", nullable = false)
    private String invoiceUuid;

    /** IBT-126 — Line identifier (1, 2, 3...) */
    @Column(name = "line_id", nullable = false)
    private String lineId;

    /** IBT-127 — Line note (optional) */
    @Column(name = "line_note", columnDefinition = "TEXT")
    private String lineNote;

    /** IBT-129 — Invoiced quantity */
    @Column(name = "quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal quantity;

    /** IBT-130 — Unit of measure code (EA, HUR, DAY, KGM...) */
    @Column(name = "unit_code", nullable = false)
    private String unitCode;

    /** IBT-131 — Line net amount (calculated: quantity × unit_price) */
    @Column(name = "line_net_amount", nullable = false, precision = 18, scale = 3)
    private BigDecimal lineNetAmount;

    /** IBT-146 — Item net price (per unit, exclusive of TAX) */
    @Column(name = "unit_price", nullable = false, precision = 18, scale = 3)
    private BigDecimal unitPrice;

    /** IBT-147 — Price discount (optional) */
    @Column(name = "price_discount", precision = 18, scale = 3)
    private BigDecimal priceDiscount;

    /** IBT-148 — Gross price before discount (optional) */
    @Column(name = "gross_price", precision = 18, scale = 3)
    private BigDecimal grossPrice;

    /** IBT-151 — VAT category code (S/Z/E/AE/O) */
    @Column(name = "vat_category_code", nullable = false)
    private String vatCategoryCode;

    /** IBT-152 — VAT rate percentage (5.0 or 0.0) */
    @Column(name = "vat_rate", precision = 5, scale = 2)
    private BigDecimal vatRate;

    /** VAT amount for this line (calculated by C2) */
    @Column(name = "vat_amount", precision = 18, scale = 3)
    private BigDecimal vatAmount;

    /** IBT-185 — VAT exemption reason text */
    @Column(name = "vat_exemption_reason_text", columnDefinition = "TEXT")
    private String vatExemptionReasonText;

    /** IBT-186 — VAT exemption reason code */
    @Column(name = "vat_exemption_reason_code")
    private String vatExemptionReasonCode;

    /** IBT-153 — Item name (mandatory) */
    @Column(name = "item_name", nullable = false)
    private String itemName;

    /** IBT-154 — Item description (optional) */
    @Column(name = "item_description", columnDefinition = "TEXT")
    private String itemDescription;

    /** BTOM-019 — Item type: GOODS or SERVICES */
    @Column(name = "item_type")
    private String itemType;

    /** IBT-158 — HS code for goods (12-digit Oman Customs code). Required when itemType=GOODS. */
    @Column(name = "hs_code", length = 12)
    private String hsCode;

    /** IBT-155 — Seller item identifier */
    @Column(name = "seller_item_id")
    private String sellerItemId;

    /** BTOM-034 — Service Type classification code (CL-12-OM) */
    @Column(name = "service_type_code")
    private String serviceTypeCode;

    /** BTOM-033 — Industrial Classification Code / ISIC (CL-08-OM-ISIC) */
    @Column(name = "isic_code")
    private String isicCode;

    /** IBT-134 — Line period start date */
    @Column(name = "line_period_start_date")
    private LocalDate linePeriodStartDate;

    /** IBT-135 — Line period end date */
    @Column(name = "line_period_end_date")
    private LocalDate linePeriodEndDate;

    /** IBT-132 — Purchase order line reference */
    @Column(name = "purchase_order_line_ref")
    private String purchaseOrderLineRef;

    /** BTOM-017 — Line amount in OMR */
    @Column(name = "line_amount_omr", precision = 18, scale = 3)
    private BigDecimal lineAmountOmr;

    /** BTOM-016 — VAT line amount in OMR */
    @Column(name = "vat_amount_omr", precision = 18, scale = 3)
    private BigDecimal vatAmountOmr;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}