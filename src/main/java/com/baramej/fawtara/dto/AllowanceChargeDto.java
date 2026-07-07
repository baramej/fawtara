package com.baramej.fawtara.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;
import java.math.BigDecimal;

/**
 * Document level allowance (IBG-20) or charge (IBG-21).
 * These apply to the whole invoice not lines.
 * Both allowances and charges use the same structure.
 */
@Data
public class AllowanceChargeDto {

    /**
     * IBT-092 / IBT-099 — Amount without TAX. MANDATORY within group.
     */
    @NotNull(message = "Allowance/charge amount is required")
    private BigDecimal amount;

    /**
     * IBT-093 / IBT-100 — Base amount. OPTIONAL.
     */
    private BigDecimal baseAmount;

    /**
     * IBT-094 / IBT-101 — Percentage. OPTIONAL.
     */
    private BigDecimal percentage;

    /**
     * IBT-097 / IBT-104 — Reason text. OPTIONAL.
     */
    private String reasonText;

    /**
     * IBT-098 / IBT-105 — Reason code. OPTIONAL.
     */
    private String reasonCode;

    /**
     * IBT-095 / IBT-102 — VAT category code. OPTIONAL.
     * S, Z, E, AE
     */
    private String vatCategoryCode;

    /**
     * IBT-096 / IBT-103 — VAT rate. OPTIONAL.
     */
    private BigDecimal vatRate;
}