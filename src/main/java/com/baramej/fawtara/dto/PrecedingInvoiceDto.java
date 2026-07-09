package com.baramej.fawtara.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * IBG-03 — PRECEDING INVOICE REFERENCE.
 * Mandatory for credit notes (invoice type 381).
 * References the original invoice being credited.
 */
@Data
public class PrecedingInvoiceDto {

    /**
     * IBT-025 — Preceding invoice reference. MANDATORY within this group.
     * The invoice number of the original invoice.
     */
    @NotBlank(message = "Preceding invoice reference is required")
    private String precedingInvoiceNumber;

    /**
     * IBT-026 — Preceding invoice issue date. Optional.
     */
    private String precedingInvoiceDate;

    /**
     * BTOM-032 — Credit note or debit note reason code. Optional.
     * From IssuanceReason code list.
     */
    private String reasonCode;

    /**
     * BTOM-031 — Preceding invoice UUID. Optional.
     */
    private String precedingInvoiceUuid;
    private String creditNoteReasonCode;


}