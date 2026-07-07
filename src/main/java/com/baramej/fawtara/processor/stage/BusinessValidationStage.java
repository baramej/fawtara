package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;

/**
 * Stage 2 Business rule validation.
 */
@Component
@Slf4j
public class BusinessValidationStage {

    public void execute(ProcessingContext ctx) {

        var invoice = ctx.getInvoice();
        var lines = ctx.getLines();
        StringBuilder errors = new StringBuilder();

        // Rule 1 Credit note must reference preceding invoice
        // IBR-17: If InvoiceTypeCode = 381, BillingReference MUST exist
        if ("381".equals(invoice.getInvoiceTypeCode())) {
            if (invoice.getPrecedingInvoiceNumber() == null
                    || invoice.getPrecedingInvoiceNumber().isBlank()) {
                errors.append("IBR-17: Credit note (381) must reference " +
                        "preceding invoice number. ");
            }
        }

        // Rule 2 B2C must have sellerUuid
        // IBR-173-OM: If buyerVatin = 997770000099, sellerUuid MUST exist
        if ("997770000099".equals(invoice.getBuyerVatin())) {
            if (invoice.getSellerUuid() == null
                    || invoice.getSellerUuid().isBlank()) {
                errors.append("IBR-173-OM: B2C invoice requires " +
                        "Seller UUID (BTOM-004). ");
            }
        }

        //  Rule 3 VAT rates must match category codes
        // S category must be 5.0%
        // Z category must be 0.0%
        for (var line : lines) {
            if ("S".equals(line.getVatCategoryCode())) {
                if (line.getVatRate() == null
                        || line.getVatRate().compareTo(new BigDecimal("5.0")) != 0) {
                    errors.append("Line ").append(line.getLineId())
                            .append(": VAT category S must have rate 5.0%. ");
                }
            }
            if ("Z".equals(line.getVatCategoryCode())) {
                if (line.getVatRate() == null
                        || line.getVatRate().compareTo(BigDecimal.ZERO) != 0) {
                    errors.append("Line ").append(line.getLineId())
                            .append(": VAT category Z must have rate 0.0%. ");
                }
            }
            if ("E".equals(line.getVatCategoryCode())
                    || "AE".equals(line.getVatCategoryCode())) {
                if (line.getVatExemptionReasonCode() == null
                        && line.getVatExemptionReasonText() == null) {
                    errors.append("Line ").append(line.getLineId())
                            .append(": Exempt/reverse charge lines require " +
                                    "exemption reason. ");
                }
            }
        }

        // ── Rule 4 — At least one line item ───────────────────────
        if (lines == null || lines.isEmpty()) {
            errors.append("Invoice must have at least one line item. ");
        }

        // ── Rule 5 — Currency must be OMR for Oman ─────────────────
        if (!"OMR".equals(invoice.getCurrencyCode())) {
            errors.append("IBR-OM-01: Currency must be OMR for Oman invoices. ");
        }

        // ── Result ─────────────────────────────────────────────────
        if (errors.length() > 0) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("VALIDATION_FAILED");
            ctx.setFailureReason(errors.toString().trim());
            log.warn("Business validation failed — uuid: {}, errors: {}",
                    invoice.getInvoiceUuid(), errors);
        } else {
            log.info("Business validation passed — uuid: {}",
                    invoice.getInvoiceUuid());
        }
    }
}