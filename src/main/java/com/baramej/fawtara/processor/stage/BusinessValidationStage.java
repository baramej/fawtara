package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Stage 2 — Business validation.
 *
 * Validates SP business rules BEFORE building XML.
 * Fast fail — rejects invalid invoices immediately.
 *
 * These rules complement Schematron (Stage 5):
 *   - Schematron validates UBL structure + PINT-OM rules
 *   - This stage validates SP intake rules + data completeness
 */
@Component
@Slf4j
public class BusinessValidationStage {

    private static final BigDecimal STANDARD_VAT_RATE =
            new BigDecimal("5.0");
    private static final BigDecimal ZERO_VAT_RATE =
            BigDecimal.ZERO;
    private static final String VATIN_PATTERN = "^OM\\d{10}$";

    public void execute(ProcessingContext ctx) {
        Invoice inv = ctx.getInvoice();
        List<InvoiceLine> lines = ctx.getLines();
        List<String> errors = new ArrayList<>();

        // ── Invoice type ──────────────────────────────────────────
        if (inv.getInvoiceTypeCode() == null) {
            errors.add("Invoice type code is required");
        } else if (!List.of("380", "381", "389", "261")
                .contains(inv.getInvoiceTypeCode())) {
            errors.add("Invoice type code must be 380 (Tax Invoice), " +
                    "381 (Credit Note), or 389 (Self-Billing). " +
                    "Got: " + inv.getInvoiceTypeCode());
        }

        // ── Credit note must reference original invoice ───────────
        if ("381".equals(inv.getInvoiceTypeCode()) || "261".equals(inv.getInvoiceTypeCode())) {
            if (inv.getPrecedingInvoiceNumber() == null
                    || inv.getPrecedingInvoiceNumber().isBlank()) {
                errors.add("IBR-17: Credit note (381) must reference " +
                        "original invoice via precedingInvoiceNumber");
            }
            if (inv.getPrecedingInvoiceUuid() == null
                    || inv.getPrecedingInvoiceUuid().isBlank()) {
                errors.add("IBR-032-OM Credit note (381) must include " +
                        "preceding invoice UUID (BTOM-031)");
            }
            if (inv.getPrecedingReasonCode() == null
                    || inv.getPrecedingReasonCode().isBlank()) {
                errors.add("IBR-023-OM: Credit note(381) must include " +
                        "credit note reason code(BTOM-032)");
            }
        }

        // ── Transaction type ──────────────────────────────────────
        if (inv.getTransactionType() == null) {
            errors.add("Transaction type is required (B2B, B2C, B2G)");
        } else if (!List.of("B2B", "B2C", "B2G", "G2B", "G2G")
                .contains(inv.getTransactionType())) {
            errors.add("Invalid transaction type: " +
                    inv.getTransactionType() +
                    ". Must be one of: B2B, B2C, B2G, G2B, G2G");
        }

        // ── Issue date ────────────────────────────────────────────
        if (inv.getIssueDate() == null) {
            errors.add("Issue date is required");
        }

        // ── Issue time required for B2C (QR code) ────────────────
        if ("B2C".equals(inv.getTransactionType())
                && (inv.getIssueTime() == null
                || inv.getIssueTime().isBlank())) {
            errors.add("Issue time is required for B2C invoices " +
                    "(needed for QR code generation)");
        }

        // ── Currency ──────────────────────────────────────────────
        if (inv.getCurrencyCode() == null
                || inv.getCurrencyCode().isBlank()) {
            errors.add("Currency code is required");
        } else if (!"OMR".equals(inv.getCurrencyCode())) {
            if (inv.getTaxAccountingCurrency() == null
                    || inv.getTaxAccountingCurrency().isBlank()) {
                errors.add("IBR-OM-01: For non-OMR invoices, " +
                        "taxAccountingCurrency=OMR must be set");
            }
        }

        // ── Seller ────────────────────────────────────────────────
        if (inv.getSellerName() == null
                || inv.getSellerName().isBlank()) {
            errors.add("Seller name is required");
        }

        if (inv.getSellerVatin() == null
                || inv.getSellerVatin().isBlank()) {
            errors.add("Seller VATIN is required");
        } else if (!inv.getSellerVatin().matches(VATIN_PATTERN)) {
            errors.add("Seller VATIN must be OM followed by 10 digits " +
                    "(e.g. OM1112345678). Got: " +
                    inv.getSellerVatin());
        }

        // IBR-010-OM: all 3 seller address lines required
        if (inv.getSellerAddressLine1() == null
                || inv.getSellerAddressLine1().isBlank()) {
            errors.add("IBR-010-OM: Seller address line 1 is required");
        }
        if (inv.getSellerAddressLine2() == null
                || inv.getSellerAddressLine2().isBlank()) {
            errors.add("IBR-010-OM: Seller address line 2 is required");
        }
        if (inv.getSellerAddressLine3() == null
                || inv.getSellerAddressLine3().isBlank()) {
            errors.add("IBR-010-OM: Seller address line 3 is required");
        }
        if (inv.getSellerCity() == null
                || inv.getSellerCity().isBlank()) {
            errors.add("IBR-010-OM: Seller city is required");
        }
        if (inv.getSellerPostCode() == null
                || inv.getSellerPostCode().isBlank()) {
            errors.add("IBR-010-OM: Seller postal code is required");
        }

        // IBR-011-OM: seller contact phone mandatory
        if (inv.getSellerContactPhone() == null
                || inv.getSellerContactPhone().isBlank()) {
            errors.add("IBR-011-OM: Seller contact phone is required");
        }

        // ── Buyer ─────────────────────────────────────────────────
        boolean isB2C = "B2C".equals(inv.getTransactionType());

        boolean foreignBuyer = inv.getBuyerCountryCode() != null
                && !"OM".equalsIgnoreCase(inv.getBuyerCountryCode());

        if (!isB2C && foreignBuyer) {
            // Export: Omani VATIN not applicable; if given it must still be valid
            if (inv.getBuyerVatin() != null && !inv.getBuyerVatin().isBlank()
                    && !inv.getBuyerVatin().matches(VATIN_PATTERN)) {
                errors.add("Buyer VATIN must be OM followed by 10 digits when provided. Got: " + inv.getBuyerVatin());
            }
        } else if (!isB2C) {
            // Domestic B2B/B2G require validated buyer VATIN
            if (inv.getBuyerVatin() == null
                    || inv.getBuyerVatin().isBlank()) {
                errors.add("Buyer VATIN is required for " +
                        inv.getTransactionType() + " invoices");
            } else if (!inv.getBuyerVatin().matches(VATIN_PATTERN)) {
                errors.add("Buyer VATIN must be OM followed by 10 digits. " +
                        "Got: " + inv.getBuyerVatin());
            }
        }


        // ── Lines ─────────────────────────────────────────────────
        if (lines == null || lines.isEmpty()) {
            errors.add("At least one invoice line is required");
        } else {
            for (int i = 0; i < lines.size(); i++) {
                InvoiceLine line = lines.get(i);
                String prefix = "Line " + (i + 1) + ": ";

                if (line.getItemName() == null
                        || line.getItemName().isBlank()) {
                    errors.add(prefix + "item name is required");
                }

                if (line.getQuantity() == null
                        || line.getQuantity()
                        .compareTo(BigDecimal.ZERO) <= 0) {
                    errors.add(prefix + "quantity must be > 0");
                }

                if (line.getUnitPrice() == null
                        || line.getUnitPrice()
                        .compareTo(BigDecimal.ZERO) < 0) {
                    errors.add(prefix +
                            "unit price cannot be negative");
                }

                if (line.getUnitCode() == null
                        || line.getUnitCode().isBlank()) {
                    errors.add(prefix + "unit code is required " +
                            "(e.g. HUR, EA, DAY, KGM)");
                }

                if (line.getVatCategoryCode() == null
                        || line.getVatCategoryCode().isBlank()) {
                    errors.add(prefix + "VAT category code is required");
                } else {
                    validateVatCategory(line, prefix, errors);
                }

                // B2B/B2G require item classification (IBR-078, IBR-081)
                if (!isB2C) {
                    if (line.getServiceTypeCode() == null
                            && line.getIsicCode() == null) {
                        errors.add(prefix +
                                "IBR-078-OM/IBR-081-OM: " +
                                "serviceTypeCode or isicCode required " +
                                "for B2B/B2G invoices");
                    }
                }
            }
        }

        // ── Result ────────────────────────────────────────────────
        if (!errors.isEmpty()) {
            String reason = "Business validation failed (" +
                    errors.size() + " error(s)):\n" +
                    String.join("\n", errors);
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("VALIDATION_FAILED");
            ctx.setFailureReason(reason);
            log.warn("Business validation FAILED — uuid: {}, " +
                    "errors: {}", inv.getInvoiceUuid(), errors.size());
            errors.forEach(e ->
                    log.warn("  Validation error: {}", e));
        } else {
            log.info("Business validation PASSED — uuid: {}",
                    inv.getInvoiceUuid());
        }
    }

    private void validateVatCategory(
            InvoiceLine line,
            String prefix,
            List<String> errors) {

        switch (line.getVatCategoryCode()) {
            case "S":
                // Standard rate must be 5.0%
                if (line.getVatRate() == null) {
                    errors.add(prefix +
                            "VAT rate is required for S (standard) category");
                } else if (line.getVatRate()
                        .compareTo(STANDARD_VAT_RATE) != 0) {
                    errors.add(prefix +
                            "VAT category S must have rate 5.0%. " +
                            "Got: " + line.getVatRate());
                }
                break;
            case "Z":
                if (line.getVatRate() == null) {
                    errors.add(prefix +
                            "VAT rate is required for Z (zero) category");
                } else if (line.getVatRate()
                        .compareTo(ZERO_VAT_RATE) != 0) {
                    errors.add(prefix +
                            "VAT category Z must have rate 0.0%. " +
                            "Got: " + line.getVatRate());
                }
                // IBR-069-OM: Z also requires exemption reason
                if ((line.getVatExemptionReasonCode() == null
                        || line.getVatExemptionReasonCode().isBlank())
                        && (line.getVatExemptionReasonText() == null
                        || line.getVatExemptionReasonText().isBlank())) {
                    errors.add(prefix +
                            "IBR-069-OM: VAT category Z requires " +
                            "exemption reason code or text");
                }
                break;
            case "E":
            case "AE":
                // Exempt/reverse charge require exemption reason
                if ((line.getVatExemptionReasonCode() == null
                        || line.getVatExemptionReasonCode().isBlank())
                        && (line.getVatExemptionReasonText() == null
                        || line.getVatExemptionReasonText().isBlank())) {
                    errors.add(prefix +
                            "VAT category " +
                            line.getVatCategoryCode() +
                            " requires exemption reason code or text");
                }
                break;
            case "O":
                // Outside scope — no VAT rate needed
                break;
            default:
                errors.add(prefix +
                        "Invalid VAT category code: " +
                        line.getVatCategoryCode() +
                        ". Must be one of: S, Z, E, AE, O");
        }
    }
}