package com.baramej.fawtara.imports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Canonical import data — from the client (API / Odoo) or drafted from a received foreign invoice. */
public record ImportRequest(
        String importType,                 // GOODS | SERVICES (import of services = reverse charge)
        Boolean creditNote,
        String selfBilledNumber,           // optional — default IMP-{yyyy}-{seq}
        String supplierInvoiceNumber,
        LocalDate supplierInvoiceDate,
        LocalDate issueDate,               // self-billed date — default import date (goods) or today
        String currency,                   // supplier currency — converted to OMR
        BigDecimal exchangeRate,           // 1 unit of currency in OMR (required if currency ≠ OMR)
        Supplier supplier,
        Address buyerAddress,              // optional — default: client import profile
        String customsDeclarationNumber,   // GOODS: bayan no.  (BTOM-021)
        LocalDate importDate,              // GOODS: import date (BTOM-020)
        String incoterms,                  // GOODS: (BTOM-022)
        String importerCustomsId,          // GOODS: ICID — default: client import profile
        String precedingNumber,            // credit note: self-billed number being credited
        LocalDate precedingDate,
        String precedingUuid,              // auto-filled when precedingNumber is one of ours
        String precedingReasonCode,        // CAN / VAT / VAL / QTY / OTH
        String note,
        List<Line> lines,
        String originalPdfBase64) {        // optional, MANUAL imports — kept for audit

    public record Supplier(String name, String street, String additionalStreet, String city, String postalZone,
                           String addressLine, String countryCode, String idScheme, String id,
                           String email, String phone) {}

    public record Address(String street, String additionalStreet, String city, String postalZone, String addressLine) {}

    public record Line(String name, String description, BigDecimal quantity, String unitCode, BigDecimal unitPrice,
                       String vatCategory, BigDecimal vatRate, String originCountry, String hsCode,
                       String exemptionReason) {}
}