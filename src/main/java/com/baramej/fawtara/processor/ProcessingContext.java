package com.baramej.fawtara.processor;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import lombok.Builder;
import lombok.Data;
import java.util.List;

/**
 * Carries all data through the processing pipeline stages.

 */
@Data
@Builder
public class ProcessingContext {

    // ── Input ─────────────────────────────────────────────────────
    /** The invoice loaded from PostgreSQL */
    private Invoice invoice;

    /** Line items loaded from PostgreSQL */
    private List<InvoiceLine> lines;

    /** VAT breakdown loaded from PostgreSQL */
    private List<InvoiceVatBreakdown> vatBreakdown;

    // ── Stage outputs ─────────────────────────────────────────────

    /** Stage 3 — Invoice UUID v5 computed from spec fields */
    private String invoiceUuidV5;

    /** Stage 4 — Built UBL 2.1 XML as string (before signing) */
    private String unsignedXml;

    /** Stage 5 — Schematron passed or failed */
    private boolean schematronPassed;

    /** Stage 5 — Schematron error detail if failed */
    private String schematronErrors;

    /** Stage 6 — Signed XML as string */
    private String signedXml;

    /** Stage 7 — QR code as base64 encoded PNG */
    private String qrCodeBase64;

    /** Stage 7 — TLV encoded string used for QR */
    private String qrTlvBase64;

    /** Stage 9 — Clearance ID from OTA (mock for now) */
    private String clearanceId;

    // ── Processing state ──────────────────────────────────────────

    /** Whether processing should continue to next stage */
    private boolean shouldContinue;

    /** Failure reason if shouldContinue = false */
    private String failureReason;

    /** Status to set on the invoice if processing fails */
    private String failureStatus;
}