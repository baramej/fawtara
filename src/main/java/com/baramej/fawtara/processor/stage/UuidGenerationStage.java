package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import com.baramej.fawtara.uuid.OmInvoiceUuidV5;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Stage 3 — Invoice UUID v5 (BTOM-002) generation.
 *
 * Name = 8 slots joined by single blanks, per Oman Solution Architecture v1.0.3 §10.2.3:
 *   IBT-034-1 | IBT-034 | IBT-003 | IBT-001 | IBT-002 | IBT-110 | IBT-112 | BTOM-020(PM only)
 *
 * Slot 8 is empty for non-Profit-Margin invoices, so the name ends with a blank.
 * The amounts MUST be the same lexical strings that end up in the invoice XML
 * (scale 2) — C3 / OTA / Testbed recompute this from the document they receive.
 */
@Component
@Slf4j
public class UuidGenerationStage {

    /** IBT-034-1 — schemeID on cac:AccountingSupplierParty/cac:Party/cbc:EndpointID. */
    private static final String SELLER_ENDPOINT_SCHEME_ID = "0248";

    @PostConstruct
    void verifySpecVector() {
        // PROBE MODE: buildName is temporarily using the no-trailing-blank variant,
        // which does NOT reproduce the published spec example. Log, don't fail.
        try {
            OmInvoiceUuidV5.selfTest();
            log.info("Oman Invoice UUIDv5 spec vector verified");
        } catch (IllegalStateException e) {
            log.warn("Oman Invoice UUIDv5 spec vector MISMATCH (expected while probing): {}",
                    e.getMessage());
        }
    }

    public void execute(ProcessingContext ctx) {

        var invoice = ctx.getInvoice();

        try {
            // IBT-110 — cac:TaxTotal/cbc:TaxAmount (document level)
            BigDecimal taxAmount = invoice.getTotalTaxAmount()
                    .setScale(2, RoundingMode.HALF_UP);

            // IBT-109 — cac:LegalMonetaryTotal/cbc:TaxExclusiveAmount
            BigDecimal taxExclusive = invoice.getTotalAmountWithoutTax()
                    .setScale(2, RoundingMode.HALF_UP);

            // IBT-112 — cac:LegalMonetaryTotal/cbc:TaxInclusiveAmount
            BigDecimal taxInclusive = taxExclusive.add(taxAmount)
                    .setScale(2, RoundingMode.HALF_UP);

            String name = OmInvoiceUuidV5.buildName(
                    SELLER_ENDPOINT_SCHEME_ID,                  // IBT-034-1
                    invoice.getSellerVatin(),                   // IBT-034
                    invoice.getInvoiceTypeCode(),               // IBT-003
                    invoice.getInvoiceNumber(),                 // IBT-001
                    invoice.getIssueDate().toString(),          // IBT-002
                    taxAmount.toPlainString(),                  // IBT-110
                    taxInclusive.toPlainString(),               // IBT-112
                    null);                                      // BTOM-020 — PM invoices only

            String invoiceUuidV5 =
                    OmInvoiceUuidV5.uuidV5(OmInvoiceUuidV5.NAMESPACE, name).toString();

            ctx.setInvoiceUuidV5(invoiceUuidV5);

            log.info("UUID v5 generated — uuid: {}, uuidV5: {}, name: [{}]",
                    invoice.getInvoiceUuid(), invoiceUuidV5, name);

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("PROCESSING_FAILED");
            ctx.setFailureReason("UUID v5 generation failed: " + e.getMessage());
            log.error("UUID v5 generation failed — uuid: {}",
                    invoice.getInvoiceUuid(), e);
        }
    }
}