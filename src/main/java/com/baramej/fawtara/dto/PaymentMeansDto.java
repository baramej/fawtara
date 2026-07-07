package com.baramej.fawtara.dto;

import lombok.Data;

/**
 * IBG-16 — PAYMENT INSTRUCTIONS. Optional.
 * How the invoice is expected to be paid.
 */
@Data
public class PaymentMeansDto {

    /**
     * IBT-081 — Payment means type code. MANDATORY within this group.
     * From UNCL4461 code list.
     * Common values:
     *   10 = In cash
     *   30 = Credit transfer
     *   48 = Bank card
     *   49 = Direct debit
     *   57 = Mobile payment
     *   ZZZ = Mutually defined
     */
    private String paymentMeansCode;

    /**
     * IBT-082 — Payment means text. Optional.
     */
    private String paymentMeansText;

    /**
     * IBG-17 CREDIT TRANSFER
     * IBT-084 — Payment account identifier (e.g. IBAN). Conditional.
     */
    private String paymentAccountId;

    /**
     * IBT-084-1 — Scheme identifier (e.g. IBAN). Optional.
     */
    private String paymentAccountScheme;

    /**
     * IBT-085 — Payment account name. Optional.
     */
    private String paymentAccountName;

    /**
     * IBT-086 — Payment service provider identifier. Optional.
     */
    private String paymentServiceProviderId;
}