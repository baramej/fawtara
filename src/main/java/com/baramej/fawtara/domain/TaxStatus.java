package com.baramej.fawtara.domain;

/** Outcome of the TDD exchange C2 → C5 (column invoices.tax_status). */
public enum TaxStatus {
    PENDING,
    TDD_SENT,   // AS4 receipt received, C5 MLS pending
    AP,
    AB,
    RE,         // C5 rejected the TDD — resubmit required
    FAILED;     // AS4 transport failed after retries

    public boolean isPositive() { return this == AP || this == AB; }
}