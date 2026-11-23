package com.baramej.fawtara.domain;

/** Oman document-flow scenarios (SA Table 3) that decide where an invoice goes. */
public enum RoutingScenario {
    DOMESTIC_PEPPOL,      // C2→C3 invoice + C2→C5 TDD
    NON_PEPPOL_BUYER,     // 0248:997770000095 — TDD only
    B2C,                  // 0248:997770000099 — TDD only
    DEEMED_SUPPLY,        // 0248:997770000096 — TDD only
    EXPORT_PEPPOL,        // foreign buyer on Peppol — invoice + TDD
    EXPORT_NON_PEPPOL,    // 0248:997770000097 — TDD only
    SELF_BILLING_IMPORT,  // 0248:997770000098 — TDD only (Phase 4)
    TESTBED_C3;           // Testbed: invoice to fixed Testbed C3

    public static final String SUB_NON_PEPPOL = "0248:997770000095";
    public static final String SUB_DEEMED     = "0248:997770000096";
    public static final String SUB_EXPORT     = "0248:997770000097";
    public static final String SUB_SB_IMPORT  = "0248:997770000098";
    public static final String SUB_B2C        = "0248:997770000099";

    public static boolean isSubstitute(String participantId) {
        return participantId != null && participantId.startsWith("0248:99777000009");
    }
}