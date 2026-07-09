package com.baramej.fawtara.dto;

import jakarta.validation.constraints.*;
import lombok.Data;
import java.math.BigDecimal;

/**
 * Represents one invoice line IBG-25 INVOICE LINE.
 * At least one line is mandatory per invoice (cardinality 1..n).
 */
@Data
public class InvoiceLineDto {

    /**
     * IBT-126 — Invoice line identifier.
     * Unique within this invoice. If not provided by client,
     * C2 assigns sequential numbers (1, 2, 3...).
     */
    private String lineId;

    /**
     * IBT-127 — Invoice line note. Optional.
     */
    private String lineNote;

    /**
     * IBT-129 — Invoiced quantity. MANDATORY. Must be > 0.
     */
    @NotNull(message = "Quantity is required")
    @DecimalMin(value = "0.0", inclusive = false, message = "Quantity must be greater than 0")
    private BigDecimal quantity;

    /**
     * IBT-130 — Invoiced quantity unit of measure code. MANDATORY.
     * UN/ECE Recommendation 20 codes.
     */
    @NotBlank(message = "Unit of measure code is required")
    private String unitCode;

    /**
     * IBT-146 — Item net price. MANDATORY.
     * Price per unit exclusive of TAX,
     * after any item price discount.
     */
    @NotNull(message = "Unit price is required")
    @DecimalMin(value = "0.0", message = "Unit price cannot be negative")
    private BigDecimal unitPrice;

    /**
     * IBT-147 — Item price discount. Optional.
     * Discount subtracted from gross price to arrive at net price.
     */
    private BigDecimal priceDiscount;

    /**
     * IBT-148 — Item gross price. Optional.
     * Unit price before discount.
     */
    private BigDecimal grossPrice;

    /**
     * IBT-151 — Invoiced item VAT category code. MANDATORY.
     * Allowed values per Oman OM VAT category codes:
     *   S  = Standard rate (5%)
     *   Z  = Zero rated (0%)
     *   E  = Exempt from VAT
     *   AE = VAT Reverse Charge
     *   O  = Services Outside Scope of Tax
     */
    @NotBlank(message = "VAT category code is required")
    @Pattern(
            regexp = "^(S|Z|E|AE|O)$",
            message = "VAT category code must be one of: S, Z, E, AE, O"
    )
    private String vatCategoryCode;

    /**
     * IBT-152 — Invoiced item VAT rate. Conditional.
     * Required when vatCategoryCode is S or Z.
     * For S: must be 5.00
     * For Z: must be 0.00
     * For E, AE, O: not required.
     */
    private BigDecimal vatRate;

    /**
     * IBT-185 — VAT exemption reason text. Conditional.
     * Required when vatCategoryCode is E (exempt).
     */
    private String vatExemptionReasonText;

    /**
     * IBT-186 — VAT exemption reason code. Conditional.
     * Required when vatCategoryCode is E (exempt).
     * From Aligned-TaxExemptionCodes code list.
     */
    private String vatExemptionReasonCode;

    /**
     * IBG-31 / IBT-153 — Item name. MANDATORY.
     */
    @NotBlank(message = "Item name is required")
    private String itemName;

    /**
     * IBT-154 — Item description. Optional.
     */
    private String itemDescription;

    /**
     * BTOM-019 — Item type. Optional.
     * Specifies if supply is goods or services.
     * From ItemType code list.
     */
    private String itemType;

    /**
     * IBT-155 — Item Seller identifier. Optional.
     * Seller's own internal item code.
     */
    private String sellerItemId;

    /** IBT-158 — HS code for goods (12-digit Oman Customs code). Required when itemType=GOODS. */
    private String hsCode;
    /**
     * BTOM-034 — Service Type classification code.
     * MANDATORY for services when not simplified/exempt.
     * Must be a valid code from CL-12-OM (e.g. '72000000' for IT services).
     */
    private String serviceTypeCode;

    /**
     * BTOM-033 — Industrial Classification Code (ISIC).
     * MANDATORY for goods/services when not simplified/exempt.
     * Must be a valid 6-digit code from CL-08-OM-ISIC (e.g. '620101' for computer programming).
     */
    private String isicCode;

    /**
     * IBT-132 — Referenced purchase order line reference. Optional.
     */
    private String purchaseOrderLineRef;

    /**
     * IBG-26 — Invoice line period. Optional.
     */
    private String linePeriodStartDate;  // IBT-134
    private String linePeriodEndDate;    // IBT-135
}