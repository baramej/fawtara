package com.baramej.fawtara.domain;

import java.util.EnumSet;
import java.util.Set;

/** Overall lifecycle of an outbound invoice (column invoices.status). */
public enum InvoiceStatus {
    QUEUED,             // accepted by API, waiting for pipeline
    PROCESSING,         // validate / build / sign / QR
    VALIDATION_FAILED,  // business or schematron rules failed — fix at source
    READY,              // signed & stored, ready to transmit
    TRANSMITTING,       // AS4 sends in progress
    AWAITING_MLS,       // transmitted, waiting for C3 / C5 MLS
    COMPLETED,          // delivery + tax reporting both positive
    ACTION_REQUIRED,    // negative MLS / undeliverable — client must act
    FAILED,             // technical failure after retries
    ON_HOLD,
    CANCELLED,
    SUPERSEDED;         // replaced by a corrected resubmission

    /** States in which nothing has reached the Peppol network yet. */
    public static final Set<InvoiceStatus> PRE_TRANSMISSION =
            EnumSet.of(QUEUED, PROCESSING, VALIDATION_FAILED, READY, ON_HOLD);

    /** States that release the duplicate guard (same number may be resubmitted). */
    public static final Set<InvoiceStatus> RELEASES_DUP_GUARD =
            EnumSet.of(VALIDATION_FAILED, CANCELLED, SUPERSEDED);

    public static InvoiceStatus of(String s) {
        try { return s == null ? null : valueOf(s); }
        catch (IllegalArgumentException e) { return null; }   // legacy values
    }
}