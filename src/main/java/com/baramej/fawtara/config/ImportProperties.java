package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "fawtara.imports")
public class ImportProperties {
    /** SA §6.5 / flow 12: report imports with a TDD built from the self-billed PINT (§6.6 table says "no exchange" — confirm with OTA) */
    private boolean reportTdd = true;
    /** TDD ReporterRole for import TDDs — 02 (C3 → C5, receiver side). Confirm with OTA / Testbed. */
    private String reporterRole = "02";
    /** Foreign Peppol invoices can't meet PINT-OM rules — record failures as warnings instead of rejecting */
    private boolean lenientForeignValidation = true;
    /** Also treat a seller with country ≠ OM as foreign (default: only endpoint scheme ≠ 0248) */
    private boolean foreignByCountry = false;
    private String numberPrefix = "IMP";
    private String creditPrefix = "IMPC";
}