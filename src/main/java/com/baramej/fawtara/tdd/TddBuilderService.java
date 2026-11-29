package com.baramej.fawtara.tdd;

import com.baramej.fawtara.entity.Invoice;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import com.baramej.fawtara.config.PeppolProperties;
import lombok.RequiredArgsConstructor;
import java.time.OffsetDateTime;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class TddBuilderService {

    private final PeppolProperties peppolProperties;

    private static final String TDD_NS  = "urn:peppol:schema:om-taxdata:1.0";
    private static final String CBC_NS  = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    private static final String CAC_NS  = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    private static final String CEC_NS  = "urn:oasis:names:specification:ubl:schema:xsd:CommonExtensionComponents-2";

    private static final String CUSTOMIZATION_ID     = "urn:peppol:taxdata:om-1";
    private static final String PROFILE_ID           = "urn:peppol:taxreporting";
    private static final String DOCTYPE_SUBMIT       = "S";

    private static final String REPORTERS_REP_ID     = "001182";
    private static final String REPORTERS_REP_SCHEME = "0242";

    public static final String RECEIVING_PARTY_SCHEME_DEFAULT = "0242";

    /** TDD-rr.gc code "01" — Sender: the party issuing/sending the reported document (usually seller). */
    public static final String REPORTER_ROLE_SENDER   = "01";
    /** TDD-rr.gc code "02" — Receiver: the party who received the reported document (usually buyer). */
    public static final String REPORTER_ROLE_RECEIVER = "02";

    /**
     * Your own AP's Peppol participant value. Used as ReportingParty when
     * reporting as Receiver (role 02) — confirmed against testbed diff:
     * expected ReportingParty was 0248:POM001182 (your AP identity), NOT the
     * buyer's VATIN pulled from inside the invoice content.
     */
    private static final String OWN_AP_PARTICIPANT_VALUE = "POM001182";

    // ── Public API ────────────────────────────────────────────────


    public TddResult buildTdd(Invoice invoice, String invoiceUuidV5,
                              String invoiceXml, String receivingPartyId,
                              String reporterRole, boolean isSelfBilling) {
        return buildTdd(invoice, invoiceUuidV5, invoiceXml, receivingPartyId,
                reporterRole, isSelfBilling, DOCTYPE_SUBMIT);
    }

    /**
     * @param documentTypeCode TDD-dtc: S = Submit, R = Resubmit, D = Disregard
     */
    public TddResult buildTdd(Invoice invoice, String invoiceUuidV5,
                              String invoiceXml, String receivingPartyId,
                              String reporterRole, boolean isSelfBilling,
                              String documentTypeCode) {
        if (invoiceXml == null || invoiceXml.isBlank()) {
            throw new IllegalArgumentException(
                    "[ibr-tdd-23] invoiceXml is required — pxs:SourceDocument must always be present. " +
                            "Invoice uuid: " + invoice.getInvoiceUuid());
        }
        if (!REPORTER_ROLE_SENDER.equals(reporterRole) && !REPORTER_ROLE_RECEIVER.equals(reporterRole)) {
            throw new IllegalArgumentException(
                    "Unsupported reporterRole '" + reporterRole + "' — expected '" + REPORTER_ROLE_SENDER
                            + "' or '" + REPORTER_ROLE_RECEIVER + "' per TDD-rr.gc");
        }
        if (!"S".equals(documentTypeCode) && !"R".equals(documentTypeCode) && !"D".equals(documentTypeCode)) {
            throw new IllegalArgumentException("Unsupported TDD DocumentTypeCode '" + documentTypeCode
                    + "' — expected S, R or D per TDD-dtc");
        }

        String tddUuid = UUID.randomUUID().toString();
        String xml = buildTddXml(tddUuid, invoiceUuidV5, invoice, invoiceXml,
                receivingPartyId, reporterRole, isSelfBilling, documentTypeCode);

        log.info("TDD built — invoice uuid: {}, tdd uuid: {}, type: {}, docTypeCode: {}, receivingParty: {}, reporterRole: {}, isSelfBilling: {}",
                invoice.getInvoiceUuid(), tddUuid, invoice.getInvoiceTypeCode(), documentTypeCode,
                receivingPartyId, reporterRole, isSelfBilling);

        return new TddResult(tddUuid, xml);
    }

    // ── XML builder ───────────────────────────────────────────────

    private String buildTddXml(String tddUuid, String invoiceUuidV5,
                               Invoice invoice, String invoiceXml,
                               String receivingPartyId, String reporterRole,
                               boolean isSelfBilling, String documentTypeCode) {
        String currency = invoice.getCurrencyCode();

        // Invoice's OWN issue date/time — used only inside ReportedDocument,
        // reporting the real fact of when the underlying invoice was issued.
        String invoiceIssueDate = invoice.getIssueDate().toString();
        String invoiceIssueTime = invoice.getIssueTime() != null
                ? invoice.getIssueTime() : "00:00:00Z";

        // TDD's OWN issue date/time — when THIS report is being submitted.
        // Must be "now", not the underlying invoice's date (confirmed by
        // testbed diff: expected today's date, not the invoice's issue date).
        OffsetDateTime now = OffsetDateTime.now();
        String tddIssueDate = now.toLocalDate().toString();
        String tddIssueTime = String.format("%02d:%02d:%02dZ", now.getHour(), now.getMinute(), now.getSecond());

        String taxExcl = invoice.getTotalAmountWithoutTax()
                .setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
        String taxAmt  = invoice.getTotalTaxAmount()
                .setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();

        // ── ReportingParty depends on which role you're reporting as ────────
        // 01 (Sender)   → you issued the invoice   → report under seller VATIN
        // 02 (Receiver) → you received the invoice → report under YOUR OWN AP
        //                  identity, not the buyer's VATIN from the invoice
        boolean isReceiver = REPORTER_ROLE_RECEIVER.equals(reporterRole);
        // Testbed-confirmed: ReportingParty = our AP id for both roles (configurable)
        String reportingPartyVatin = peppolProperties.getTddReportingParty();

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<pxs:TaxData\n");
        sb.append("  xmlns:pxs=\"").append(TDD_NS).append("\"\n");
        sb.append("  xmlns:cbc=\"").append(CBC_NS).append("\"\n");
        sb.append("  xmlns:cac=\"").append(CAC_NS).append("\"\n");
        sb.append("  xmlns:cec=\"").append(CEC_NS).append("\">\n");

        // Root — cbc:UUID only, no cbc:ID (ibr-tdd-03). IssueDate/IssueTime = now.
        sb.append("  <cbc:CustomizationID>").append(CUSTOMIZATION_ID).append("</cbc:CustomizationID>\n");
        sb.append("  <cbc:ProfileID>").append(PROFILE_ID).append("</cbc:ProfileID>\n");
        sb.append("  <cbc:UUID>").append(tddUuid).append("</cbc:UUID>\n");
        sb.append("  <cbc:IssueDate>").append(tddIssueDate).append("</cbc:IssueDate>\n");
        sb.append("  <cbc:IssueTime>").append(tddIssueTime).append("</cbc:IssueTime>\n");
        sb.append("  <pxs:DocumentTypeCode>").append(documentTypeCode).append("</pxs:DocumentTypeCode>\n");
        sb.append("  <pxs:DocumentScope>D</pxs:DocumentScope>\n");
        sb.append("  <pxs:ReporterRole>").append(reporterRole).append("</pxs:ReporterRole>\n");

        // ReportingParty — EndpointID only (ibr-tdd-10), role-dependent
        sb.append("  <pxs:ReportingParty>\n");
        sb.append("    <cbc:EndpointID schemeID=\"0248\">")
                .append(escapeXml(reportingPartyVatin))
                .append("</cbc:EndpointID>\n");
        sb.append("  </pxs:ReportingParty>\n");

        // ReceivingParty — parameterised, never hardcoded (always the Tax Authority / C5)
        sb.append("  <pxs:ReceivingParty>\n");
        sb.append("    <cbc:EndpointID schemeID=\"").append(RECEIVING_PARTY_SCHEME_DEFAULT).append("\">")
                .append(escapeXml(receivingPartyId))
                .append("</cbc:EndpointID>\n");
        sb.append("  </pxs:ReceivingParty>\n");

        // ReportersRepresentative — full MLSP ID
        sb.append("  <pxs:ReportersRepresentative>\n");
        sb.append("    <cac:PartyIdentification>\n");
        sb.append("      <cbc:ID schemeID=\"").append(REPORTERS_REP_SCHEME).append("\">")
                .append(peppolProperties.getMlsValue())
                .append("</cbc:ID>\n");
        sb.append("    </cac:PartyIdentification>\n");
        sb.append("  </pxs:ReportersRepresentative>\n");

        // ReportedTransaction — IssueDate/IssueTime = now, same as root (this
        // is the reporting event's own timestamp, not the invoice's date).
        sb.append("  <pxs:ReportedTransaction>\n");
        sb.append("    <cbc:IssueDate>").append(tddIssueDate).append("</cbc:IssueDate>\n");
        sb.append("    <cbc:IssueTime>").append(tddIssueTime).append("</cbc:IssueTime>\n");

        // ReportedDocument (ibr-tdd-22) — dates here are the INVOICE's own,
        // real issue date/time — this reports a fact about the invoice.
        String reportedCustomizationId = isSelfBilling
                ? "urn:peppol:pint:selfbilling-1@om-1"
                : "urn:peppol:pint:billing-1@om-1";
        String reportedProfileId = isSelfBilling
                ? "urn:peppol:bis:selfbilling"
                : "urn:peppol:bis:billing";

        sb.append("    <pxs:ReportedDocument>\n");
        sb.append("      <cbc:CustomizationID>").append(reportedCustomizationId).append("</cbc:CustomizationID>\n");
        sb.append("      <cbc:ProfileID>").append(reportedProfileId).append("</cbc:ProfileID>\n");
        sb.append("      <cbc:ID>").append(escapeXml(invoice.getInvoiceNumber())).append("</cbc:ID>\n");
        sb.append("      <cbc:UUID>").append(invoiceUuidV5).append("</cbc:UUID>\n");
        sb.append("      <cbc:IssueDate>").append(invoiceIssueDate).append("</cbc:IssueDate>\n");
        sb.append("      <cbc:IssueTime>").append(invoiceIssueTime).append("</cbc:IssueTime>\n");
        sb.append("      <pxs:DocumentTypeCode>").append(invoice.getInvoiceTypeCode()).append("</pxs:DocumentTypeCode>\n");
        sb.append("      <cbc:DocumentCurrencyCode>").append(currency).append("</cbc:DocumentCurrencyCode>\n");

        // Seller — AdditionalAccountID (Seller UUID, B2C-only) omitted entirely
        // when absent, instead of emitting an empty element.
        sb.append("      <cac:AccountingSupplierParty>\n");
        if (invoice.getSellerUuid() != null && !invoice.getSellerUuid().isBlank()) {
            sb.append("        <cbc:AdditionalAccountID>")
                    .append(escapeXml(invoice.getSellerUuid()))
                    .append("</cbc:AdditionalAccountID>\n");
        }
        sb.append("        <cac:Party>\n");
        // Seller VATIN omitted for imports / PM self-invoice (ibr-tdd-42) — never emit an empty CompanyID
        if (invoice.getSellerVatin() != null && !invoice.getSellerVatin().isBlank()) {
            sb.append("          <cac:PartyTaxScheme>\n");
            sb.append("            <cbc:CompanyID>").append(escapeXml(invoice.getSellerVatin())).append("</cbc:CompanyID>\n");
            sb.append("            <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n");
            sb.append("          </cac:PartyTaxScheme>\n");
        }
        sb.append("          <cac:PartyLegalEntity>\n");
        sb.append("            <cbc:RegistrationName>").append(escapeXml(invoice.getSellerName())).append("</cbc:RegistrationName>\n");
        sb.append("          </cac:PartyLegalEntity>\n");
        sb.append("        </cac:Party>\n");
        sb.append("      </cac:AccountingSupplierParty>\n");

        // Buyer
        sb.append("      <cac:AccountingCustomerParty>\n");
        sb.append("        <cac:Party>\n");
        sb.append("          <cac:PartyTaxScheme>\n");
        sb.append("            <cbc:CompanyID>").append(escapeXml(invoice.getBuyerVatin())).append("</cbc:CompanyID>\n");
        sb.append("            <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n");
        sb.append("          </cac:PartyTaxScheme>\n");
        sb.append("          <cac:PartyLegalEntity>\n");
        sb.append("            <cbc:RegistrationName>").append(escapeXml(invoice.getBuyerName())).append("</cbc:RegistrationName>\n");
        sb.append("          </cac:PartyLegalEntity>\n");
        sb.append("        </cac:Party>\n");
        sb.append("      </cac:AccountingCustomerParty>\n");

        // Tax total
        sb.append("      <cac:TaxTotal>\n");
        sb.append("        <cbc:TaxAmount currencyID=\"").append(currency).append("\">")
                .append(taxAmt).append("</cbc:TaxAmount>\n");
        sb.append("      </cac:TaxTotal>\n");

        // Monetary total
        sb.append("      <pxs:MonetaryTotal>\n");
        sb.append("        <cbc:TaxExclusiveAmount currencyID=\"").append(currency).append("\">")
                .append(taxExcl).append("</cbc:TaxExclusiveAmount>\n");
        sb.append("      </pxs:MonetaryTotal>\n");

        sb.append("    </pxs:ReportedDocument>\n");

        // CustomContent — BTOM-20 (jurisdiction-specific business term), required


        // SourceDocument — MANDATORY per ibr-tdd-23, no conditional
        String embedded = invoiceXml.replaceFirst("^<\\?xml[^?]*\\?>\\s*", "").trim();
        sb.append("    <pxs:SourceDocument>\n");
        sb.append("      <cec:ExtensionContent>\n");
        sb.append(embedded).append("\n");
        sb.append("      </cec:ExtensionContent>\n");
        sb.append("    </pxs:SourceDocument>\n");

        sb.append("  </pxs:ReportedTransaction>\n");
        sb.append("</pxs:TaxData>\n");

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

    public record TddResult(String tddUuid, String tddXml) {}
}