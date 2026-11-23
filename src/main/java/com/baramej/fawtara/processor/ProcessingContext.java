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
    private Invoice invoice;
    private List<InvoiceLine> lines;
    private List<InvoiceVatBreakdown> vatBreakdown;

    // ── Stage 3 outputs ───────────────────────────────────────────
    /** Invoice UUID v5 computed from spec fields per BTOM-002 */
    private String invoiceUuidV5;

    // ── Stage 4 outputs ───────────────────────────────────────────
    /** UBL 2.1 XML as string (unsigned) */
    private String unsignedXml;

    // ── Stage 4B outputs (TDD) ────────────────────────────────────
    /** TDD XML as string */
    private String tddXml;

    /** TDD UUID (UUID v4 per spec TDT-003) */
    private String tddUuid;

    // ── Stage 5 outputs ───────────────────────────────────────────
    private boolean schematronPassed;
    private String schematronErrors;
    /** Official PINT-OM validation findings (fatal + warnings) */
    private java.util.List<com.baramej.fawtara.entity.InvoiceFinding> pintFindings;
    /** Official OM-TDD validation findings */
    private java.util.List<com.baramej.fawtara.entity.InvoiceFinding> tddFindings;

    // ── Stage 6 outputs ───────────────────────────────────────────
    /** Signed XML as string */
    private String signedXml;

    // ── Stage 7 outputs ───────────────────────────────────────────
    /** QR code as base64 encoded PNG */
    private String qrCodeBase64;

    /** TLV base64 string used as QR content */
    private String qrTlvBase64;

    // ── Processing state ──────────────────────────────────────────
    @Builder.Default
    private boolean shouldContinue = true;
    private String failureReason;
    private String failureStatus;
}