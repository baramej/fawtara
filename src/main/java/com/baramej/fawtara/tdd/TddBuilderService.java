package com.baramej.fawtara.tdd;

import com.baramej.fawtara.entity.Invoice;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * TDD (Tax Data Document) Builder.
 *
 * Builds the Peppol OM Tax Data Document that is submitted
 * to C5 (OTA tax endpoint) in parallel with the invoice
 * transmission to C3 (buyer AP).
 *
 * Document Type Identifier:
 *   urn:peppol:schema:omtaxdata:1.0::TaxData
 *   ##urn:peppol:taxdata:om-1::1.0
 *
 * Key UUID fields per Oman Solution Architecture v1.0.1:
 *   TDT-003 = TDD UUID    → UUID v4, generated fresh per C2 submission
 *   BTOM-002 = Invoice UUID v5 → from Stage 3 (same as in invoice XML)
 *
 * The TDD is lightweight — it references the invoice by UUID
 * and carries the minimal tax reporting fields needed by OTA.
 *
 * Note: The official OM TDD XSD schema is at:
 *   https://test-docs.peppol.eu/pint/pint-om/om-tdd/
 * Until we have the XSD, we build the XML per the spec fields
 * described in Oman Solution Architecture v1.0.1 Section 10.
 */
@Service
@Slf4j
public class TddBuilderService {

    private static final String TDD_CUSTOMIZATION_ID =
            "urn:peppol:taxdata:om-1";

    private static final String TDD_PROFILE_ID =
            "urn:peppol:bis:taxreporting";

    private static final String TDD_NAMESPACE =
            "urn:peppol:schema:om-taxdata:1.0";

    /**
     * Build TDD XML for a cleared invoice.
     *
     * Returns the TDD UUID (TDT-003) so it can be stored
     * in the invoice record for tracking and resubmission.
     *
     * @param invoice      the cleared invoice entity
     * @param invoiceUuidV5 the deterministic UUID v5 from Stage 3
     * @return TddResult containing the XML and the TDD UUID
     */
    public TddResult buildTdd(Invoice invoice, String invoiceUuidV5) {

        // TDD UUID = UUID v4 per spec (fresh per C2 submission)
        String tddUuid = UUID.randomUUID().toString();

        String issueDate = invoice.getIssueDate().toString();
        String issueDateTime = issueDate + "T" +
                (invoice.getIssueTime() != null
                        ? invoice.getIssueTime()
                        : "00:00:00");

        String totalWithTax = invoice.getTotalAmountWithTax()
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();
        String totalTax = invoice.getTotalTaxAmount()
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();
        String totalWithoutTax = invoice.getTotalAmountWithoutTax()
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();

        // Build TDD XML per Oman TDD specification
        // Reference: Oman Solution Architecture v1.0.1 Section 10
        String xml = buildTddXml(
                tddUuid,
                invoiceUuidV5,
                invoice,
                issueDateTime,
                totalWithTax,
                totalTax,
                totalWithoutTax);

        log.info("TDD built — invoice uuid: {}, tdd uuid: {}, " +
                        "type: {}", invoice.getInvoiceUuid(),
                tddUuid, invoice.getInvoiceTypeCode());

        return new TddResult(tddUuid, xml);
    }

    private String buildTddXml(
            String tddUuid,
            String invoiceUuidV5,
            Invoice invoice,
            String issueDateTime,
            String totalWithTax,
            String totalTax,
            String totalWithoutTax) {

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<TaxData\n");
        sb.append("  xmlns=\"").append(TDD_NAMESPACE).append("\"\n");
        sb.append("  xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n");

        // TDT-001 — CustomizationID
        sb.append("  <CustomizationID>")
                .append(TDD_CUSTOMIZATION_ID)
                .append("</CustomizationID>\n");

        // TDT-002 — ProfileID
        sb.append("  <ProfileID>")
                .append(TDD_PROFILE_ID)
                .append("</ProfileID>\n");

        // TDT-003 — TDD unique identifier (UUID v4)
        sb.append("  <ID>").append(tddUuid).append("</ID>\n");

        // TDT-004 — Issue date time
        sb.append("  <IssueDateTime>")
                .append(issueDateTime)
                .append("</IssueDateTime>\n");

        // TDT-005 — Invoice type code
        sb.append("  <InvoiceTypeCode>")
                .append(invoice.getInvoiceTypeCode())
                .append("</InvoiceTypeCode>\n");

        // TDT-006 — Invoice UUID v5 reference (BTOM-002)
        sb.append("  <InvoiceUUID>")
                .append(invoiceUuidV5)
                .append("</InvoiceUUID>\n");

        // TDT-007 — Invoice number (IBT-001)
        sb.append("  <InvoiceNumber>")
                .append(escapeXml(invoice.getInvoiceNumber()))
                .append("</InvoiceNumber>\n");

        // TDT-008 — Invoice issue date
        sb.append("  <InvoiceIssueDate>")
                .append(invoice.getIssueDate())
                .append("</InvoiceIssueDate>\n");

        // TDT-009 — Currency code
        sb.append("  <DocumentCurrencyCode>")
                .append(invoice.getCurrencyCode())
                .append("</DocumentCurrencyCode>\n");

        // TDT-010 — Seller VATIN
        sb.append("  <SellerVATIN>")
                .append(escapeXml(invoice.getSellerVatin()))
                .append("</SellerVATIN>\n");

        // TDT-011 — Seller name
        sb.append("  <SellerName>")
                .append(escapeXml(invoice.getSellerName()))
                .append("</SellerName>\n");

        // TDT-012 — Buyer VATIN
        sb.append("  <BuyerVATIN>")
                .append(escapeXml(invoice.getBuyerVatin()))
                .append("</BuyerVATIN>\n");

        // TDT-013 — Buyer name
        sb.append("  <BuyerName>")
                .append(escapeXml(invoice.getBuyerName()))
                .append("</BuyerName>\n");

        // TDT-014 — Total amount without tax (IBT-109)
        sb.append("  <TaxExclusiveAmount currencyID=\"")
                .append(invoice.getCurrencyCode())
                .append("\">")
                .append(totalWithoutTax)
                .append("</TaxExclusiveAmount>\n");

        // TDT-015 — Total tax amount (IBT-110)
        sb.append("  <TaxAmount currencyID=\"")
                .append(invoice.getCurrencyCode())
                .append("\">")
                .append(totalTax)
                .append("</TaxAmount>\n");

        // TDT-016 — Total amount with tax (IBT-112)
        sb.append("  <TaxInclusiveAmount currencyID=\"")
                .append(invoice.getCurrencyCode())
                .append("\">")
                .append(totalWithTax)
                .append("</TaxInclusiveAmount>\n");

        // Transaction type (BTOM-001)
        sb.append("  <TransactionType>")
                .append(escapeXml(invoice.getTransactionType()))
                .append("</TransactionType>\n");

        // Preceding invoice reference for credit notes
        if (invoice.getPrecedingInvoiceNumber() != null) {
            sb.append("  <PrecedingInvoiceNumber>")
                    .append(escapeXml(
                            invoice.getPrecedingInvoiceNumber()))
                    .append("</PrecedingInvoiceNumber>\n");
        }

        sb.append("</TaxData>\n");

        return sb.toString();
    }

    private String escapeXml(String value) {
        if (value == null) return "";
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    /**
     * Result container for TDD build output.
     */
    public record TddResult(String tddUuid, String tddXml) {}
}