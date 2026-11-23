package com.baramej.fawtara.domain;

/** Outcome of the invoice exchange C2 → C3 (column invoices.delivery_status). */
public enum DeliveryStatus {
    PENDING,         // not yet attempted
    NOT_APPLICABLE,  // TDD-only scenario (B2C, buyer not on Peppol, export…)
    SENT,            // AS4 receipt received, MLS pending
    AP,              // MLS: delivered with confirmation
    AB,              // MLS: delivered without confirmation
    RE,              // MLS: rejected / C4 unreachable
    FAILED;          // AS4 transport failed after retries

    public boolean isPositive() { return this == AP || this == AB || this == NOT_APPLICABLE; }
}