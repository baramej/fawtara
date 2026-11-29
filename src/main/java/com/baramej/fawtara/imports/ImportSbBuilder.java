package com.baramej.fawtara.imports;

import com.baramej.fawtara.uuid.OmInvoiceUuidV5;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SA §6.5 / flow 12 — builds the self-billed PINT-OM document that our C3 issues for an IMPORT
 * (foreign seller → Omani buyer). It is never sent to the seller; it only feeds the TDD.
 *
 *   IBT-003  389 (credit: 261)        BTOM-001  import of goods  10000000000010000000
 *                                               import services 10000000100000000000 (RCM)
 *   Seller   EndpointID 0248:997770000098 (SA §10.3.1 #3), no VATIN (IBR-006), PartyIdentification (IBR-007)
 *   Buyer    our client: VATIN (IBR-017), country OM (IBR-020), full address (IBR-019)
 *   Goods    bayan no. / import date / Incoterms (IBR-085), ICID (IBR-153), origin per line (IBR-084)
 *   Single currency OMR (foreign amounts are converted by the caller).
 */
@Component
public class ImportSbBuilder {

    public static final String SUBSTITUTE_SELLER = "997770000098";
    public static final String BITMAP_GOODS = "10000000000010000000";
    public static final String BITMAP_SERVICES = "10000000100000000000";

    public record Party(String name, String street, String additionalStreet, String city, String postalZone,
                        String addressLine, String countryCode, String idScheme, String id,
                        String email, String phone) {}

    public record Line(String name, String description, BigDecimal quantity, String unitCode,
                       BigDecimal unitPrice, String vatCategory, BigDecimal vatRate,
                       String originCountry, String hsCode, String exemptionReason) {}

    public record Input(String importType,            // GOODS | SERVICES
                        boolean creditNote,
                        String number, LocalDate issueDate, String issueTime,
                        Party seller, Party buyer, String buyerVatin,
                        String customsDeclarationNumber, LocalDate importDate, String incoterms,
                        String importerCustomsId,
                        String supplierInvoiceNumber, LocalDate supplierInvoiceDate,
                        String precedingNumber, LocalDate precedingDate, String precedingUuid, String precedingReasonCode,
                        String note, List<Line> lines) {}

    public record Output(String xml, String invoiceUuidV5, String typeCode,
                         BigDecimal taxExclusive, BigDecimal tax, BigDecimal taxInclusive) {}

    public Output build(Input in) {
        boolean goods = "GOODS".equalsIgnoreCase(in.importType());
        boolean cn = in.creditNote();
        String root = cn ? "CreditNote" : "Invoice";
        String typeCode = cn ? "261" : "389";
        String lineEl = cn ? "CreditNoteLine" : "InvoiceLine";
        String qtyEl = cn ? "CreditedQuantity" : "InvoicedQuantity";

        // ── Lines & VAT breakdown ──
        BigDecimal lineTotal = BigDecimal.ZERO;
        Map<String, BigDecimal> breakdown = new LinkedHashMap<>();   // "S|5" → taxable amount
        List<String> lineXml = new ArrayList<>();
        int n = 0;
        for (Line l : in.lines()) {
            n++;
            String cat = l.vatCategory() == null ? "S" : l.vatCategory();
            BigDecimal rate = l.vatRate() == null ? ("S".equals(cat) ? new BigDecimal("5") : BigDecimal.ZERO) : l.vatRate();
            BigDecimal net = l.quantity().multiply(l.unitPrice()).setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineVat = net.multiply(rate).divide(BigDecimal.valueOf(100), 3, RoundingMode.HALF_UP); // baisa (IBR-168)
            lineTotal = lineTotal.add(net);
            breakdown.merge(cat + "|" + plain(rate), net, BigDecimal::add);

            StringBuilder x = new StringBuilder();
            x.append("  <cac:").append(lineEl).append(">\n");
            x.append("    <cbc:ID>").append(n).append("</cbc:ID>\n");
            x.append("    <cbc:").append(qtyEl).append(" unitCode=\"").append(esc(nz(l.unitCode(), goods ? "H87" : "C62")))
                    .append("\">").append(plain(l.quantity())).append("</cbc:").append(qtyEl).append(">\n");
            x.append("    <cbc:LineExtensionAmount currencyID=\"OMR\">").append(amt(net)).append("</cbc:LineExtensionAmount>\n");
            x.append("    <cac:Item>\n");
            if (l.description() != null && !l.description().isBlank()) {
                x.append("      <cbc:Description>").append(esc(l.description())).append("</cbc:Description>\n");
            }
            x.append("      <cbc:Name>").append(esc(l.name())).append("</cbc:Name>\n");
            // BTOM-019 Goods / Services identification (IBR-078, CL-07)
            x.append("      <cac:ItemSpecificationDocumentReference><cbc:ID schemeName=\"MP\">00000000</cbc:ID>")
                    .append("<cbc:DocumentTypeCode>").append(goods ? "G" : "S").append("</cbc:DocumentTypeCode>")
                    .append("</cac:ItemSpecificationDocumentReference>\n");
            if (goods && l.originCountry() != null) {
                x.append("      <cac:OriginCountry><cbc:IdentificationCode>").append(esc(l.originCountry().toUpperCase()))
                        .append("</cbc:IdentificationCode></cac:OriginCountry>\n");
            }
            if (goods && l.hsCode() != null && !l.hsCode().isBlank()) {
                x.append("      <cac:CommodityClassification><cbc:ItemClassificationCode listID=\"HS\">")
                        .append(esc(l.hsCode())).append("</cbc:ItemClassificationCode></cac:CommodityClassification>\n");
            }
            x.append("      <cac:ClassifiedTaxCategory>\n");
            x.append("        <cbc:ID>").append(esc(cat)).append("</cbc:ID>\n");
            x.append("        <cbc:Percent>").append(plain(rate)).append("</cbc:Percent>\n");
            x.append("        <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n");
            x.append("      </cac:ClassifiedTaxCategory>\n");
            x.append("    </cac:Item>\n");
            x.append("    <cac:Price>\n");
            x.append("      <cbc:PriceAmount currencyID=\"OMR\">").append(plain(l.unitPrice())).append("</cbc:PriceAmount>\n");
            x.append("    </cac:Price>\n");
            x.append("    <cac:ItemPriceExtension>\n");
            x.append("      <cbc:Amount currencyID=\"OMR\">").append(amt3(net.add(lineVat))).append("</cbc:Amount>\n");
            x.append("      <cac:TaxTotal><cbc:TaxAmount currencyID=\"OMR\">").append(amt3(lineVat))
                    .append("</cbc:TaxAmount></cac:TaxTotal>\n");
            x.append("    </cac:ItemPriceExtension>\n");
            x.append("  </cac:").append(lineEl).append(">\n");
            lineXml.add(x.toString());
        }

        BigDecimal taxTotal = BigDecimal.ZERO;
        StringBuilder subtotals = new StringBuilder();
        for (Map.Entry<String, BigDecimal> e : breakdown.entrySet()) {
            String[] k = e.getKey().split("\\|");
            BigDecimal taxable = e.getValue();
            BigDecimal tax = taxable.multiply(new BigDecimal(k[1])).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            taxTotal = taxTotal.add(tax);
            subtotals.append("    <cac:TaxSubtotal>\n");
            subtotals.append("      <cbc:TaxableAmount currencyID=\"OMR\">").append(amt(taxable)).append("</cbc:TaxableAmount>\n");
            subtotals.append("      <cbc:TaxAmount currencyID=\"OMR\">").append(amt(tax)).append("</cbc:TaxAmount>\n");
            subtotals.append("      <cac:TaxCategory>\n");
            subtotals.append("        <cbc:ID>").append(esc(k[0])).append("</cbc:ID>\n");
            subtotals.append("        <cbc:Percent>").append(k[1]).append("</cbc:Percent>\n");
            if (!"S".equals(k[0])) {
                String reason = in.lines().stream().filter(l -> k[0].equals(nz(l.vatCategory(), "S")))
                        .map(Line::exemptionReason).filter(r -> r != null && !r.isBlank()).findFirst().orElse(null);
                if (reason != null) subtotals.append("        <cbc:TaxExemptionReason>").append(esc(reason)).append("</cbc:TaxExemptionReason>\n");
            }
            subtotals.append("        <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n");
            subtotals.append("      </cac:TaxCategory>\n");
            subtotals.append("    </cac:TaxSubtotal>\n");
        }
        BigDecimal taxInclusive = lineTotal.add(taxTotal);

        String issueDate = in.issueDate().toString();
        String uuid = OmInvoiceUuidV5.generate("0248", SUBSTITUTE_SELLER, typeCode, in.number(), issueDate,
                amt(taxTotal), amt(taxInclusive));

        // ── Document ──
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<").append(root).append(" xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:").append(root).append("-2\"\n");
        sb.append("  xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\"\n");
        sb.append("  xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\">\n");
        sb.append("  <cbc:CustomizationID>urn:peppol:pint:selfbilling-1@om-1</cbc:CustomizationID>\n");
        sb.append("  <cbc:ProfileID>urn:peppol:bis:selfbilling</cbc:ProfileID>\n");
        sb.append("  <cbc:ID>").append(esc(in.number())).append("</cbc:ID>\n");
        sb.append("  <cbc:UUID>").append(uuid).append("</cbc:UUID>\n");
        sb.append("  <cbc:IssueDate>").append(issueDate).append("</cbc:IssueDate>\n");
        sb.append("  <cbc:IssueTime>").append(esc(nz(in.issueTime(), "00:00:00"))).append("</cbc:IssueTime>\n");
        sb.append("  <cbc:").append(cn ? "CreditNoteTypeCode" : "InvoiceTypeCode").append(" name=\"")
                .append(goods ? BITMAP_GOODS : BITMAP_SERVICES).append("\">").append(typeCode)
                .append("</cbc:").append(cn ? "CreditNoteTypeCode" : "InvoiceTypeCode").append(">\n");
        String note = "Self-billed import document (not sent to the supplier)"
                + (in.supplierInvoiceNumber() != null ? " — supplier invoice " + in.supplierInvoiceNumber()
                + (in.supplierInvoiceDate() != null ? " of " + in.supplierInvoiceDate() : "") : "")
                + (in.note() != null && !in.note().isBlank() ? ". " + in.note() : "");
        sb.append("  <cbc:Note>").append(esc(note)).append("</cbc:Note>\n");
        sb.append("  <cbc:DocumentCurrencyCode>OMR</cbc:DocumentCurrencyCode>\n");

        if (cn && in.precedingNumber() != null) {
            sb.append("  <cac:BillingReference>\n    <cac:InvoiceDocumentReference>\n");
            sb.append("      <cbc:ID>").append(esc(in.precedingNumber())).append("</cbc:ID>\n");
            if (in.precedingUuid() != null) sb.append("      <cbc:UUID>").append(esc(in.precedingUuid())).append("</cbc:UUID>\n");
            if (in.precedingDate() != null) sb.append("      <cbc:IssueDate>").append(in.precedingDate()).append("</cbc:IssueDate>\n");
            if (in.precedingReasonCode() != null) sb.append("      <cbc:DocumentStatusCode>").append(esc(in.precedingReasonCode())).append("</cbc:DocumentStatusCode>\n");
            sb.append("    </cac:InvoiceDocumentReference>\n  </cac:BillingReference>\n");
        }

        // Seller — foreign supplier, substitute endpoint
        Party s = in.seller();
        sb.append("  <cac:AccountingSupplierParty>\n    <cac:Party>\n");
        sb.append("      <cbc:EndpointID schemeID=\"0248\">").append(SUBSTITUTE_SELLER).append("</cbc:EndpointID>\n");
        sb.append("      <cac:PartyIdentification><cbc:ID schemeName=\"").append(esc(nz(s.idScheme(), "OTHID"))).append("\">")
                .append(esc(nz(s.id(), nz(in.supplierInvoiceNumber(), "NA")))).append("</cbc:ID></cac:PartyIdentification>\n");
        sb.append(address(s, "      "));
        sb.append("      <cac:PartyLegalEntity><cbc:RegistrationName>").append(esc(s.name()))
                .append("</cbc:RegistrationName></cac:PartyLegalEntity>\n");
        // IBR-011: seller contact telephone is mandatory
        sb.append("      <cac:Contact><cbc:Telephone>").append(esc(nz(s.phone(), "NA"))).append("</cbc:Telephone>");
        if (s.email() != null && !s.email().isBlank()) {
            sb.append("<cbc:ElectronicMail>").append(esc(s.email())).append("</cbc:ElectronicMail>");
        }
        sb.append("</cac:Contact>\n");
        sb.append("    </cac:Party>\n  </cac:AccountingSupplierParty>\n");

        // Buyer — our client (issuer of the self-billed document)
        Party b = in.buyer();
        sb.append("  <cac:AccountingCustomerParty>\n    <cac:Party>\n");
        sb.append("      <cbc:EndpointID schemeID=\"0248\">").append(esc(in.buyerVatin())).append("</cbc:EndpointID>\n");
        if (goods) {
            sb.append("      <cac:PartyIdentification><cbc:ID schemeName=\"ICID\">").append(esc(in.importerCustomsId()))
                    .append("</cbc:ID></cac:PartyIdentification>\n");
        }
        sb.append(address(b, "      "));
        sb.append("      <cac:PartyTaxScheme><cbc:CompanyID>").append(esc(in.buyerVatin()))
                .append("</cbc:CompanyID><cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme></cac:PartyTaxScheme>\n");
        sb.append("      <cac:PartyLegalEntity><cbc:RegistrationName>").append(esc(b.name()))
                .append("</cbc:RegistrationName></cac:PartyLegalEntity>\n");
        sb.append("    </cac:Party>\n  </cac:AccountingCustomerParty>\n");

        if (goods) {
            sb.append("  <cac:Delivery>\n");
            sb.append("    <cac:DeliveryTerms><cbc:ID schemeID=\"incoterms\">").append(esc(in.incoterms())).append("</cbc:ID></cac:DeliveryTerms>\n");
            sb.append("    <cac:Shipment>\n");
            sb.append("      <cbc:ID>").append(esc(in.customsDeclarationNumber())).append("</cbc:ID>\n");
            sb.append("      <cac:Delivery><cbc:ActualDeliveryDate>").append(in.importDate()).append("</cbc:ActualDeliveryDate></cac:Delivery>\n");
            sb.append("    </cac:Shipment>\n");
            sb.append("  </cac:Delivery>\n");
        }

        sb.append("  <cac:TaxTotal>\n");
        sb.append("    <cbc:TaxAmount currencyID=\"OMR\">").append(amt(taxTotal)).append("</cbc:TaxAmount>\n");
        sb.append(subtotals);
        sb.append("  </cac:TaxTotal>\n");
        sb.append("  <cac:LegalMonetaryTotal>\n");
        sb.append("    <cbc:LineExtensionAmount currencyID=\"OMR\">").append(amt(lineTotal)).append("</cbc:LineExtensionAmount>\n");
        sb.append("    <cbc:TaxExclusiveAmount currencyID=\"OMR\">").append(amt(lineTotal)).append("</cbc:TaxExclusiveAmount>\n");
        sb.append("    <cbc:TaxInclusiveAmount currencyID=\"OMR\">").append(amt(taxInclusive)).append("</cbc:TaxInclusiveAmount>\n");
        sb.append("    <cbc:PayableAmount currencyID=\"OMR\">").append(amt(taxInclusive)).append("</cbc:PayableAmount>\n");
        sb.append("  </cac:LegalMonetaryTotal>\n");
        lineXml.forEach(sb::append);
        sb.append("</").append(root).append(">\n");

        return new Output(sb.toString(), uuid, typeCode, lineTotal, taxTotal, taxInclusive);
    }

    private static String address(Party p, String ind) {
        StringBuilder a = new StringBuilder();
        a.append(ind).append("<cac:PostalAddress>\n");
        if (p.street() != null) a.append(ind).append("  <cbc:StreetName>").append(esc(p.street())).append("</cbc:StreetName>\n");
        if (p.additionalStreet() != null) a.append(ind).append("  <cbc:AdditionalStreetName>").append(esc(p.additionalStreet())).append("</cbc:AdditionalStreetName>\n");
        if (p.city() != null) a.append(ind).append("  <cbc:CityName>").append(esc(p.city())).append("</cbc:CityName>\n");
        if (p.postalZone() != null) a.append(ind).append("  <cbc:PostalZone>").append(esc(p.postalZone())).append("</cbc:PostalZone>\n");
        if (p.addressLine() != null) a.append(ind).append("  <cac:AddressLine><cbc:Line>").append(esc(p.addressLine())).append("</cbc:Line></cac:AddressLine>\n");
        a.append(ind).append("  <cac:Country><cbc:IdentificationCode>").append(esc(nz(p.countryCode(), "OM").toUpperCase()))
                .append("</cbc:IdentificationCode></cac:Country>\n");
        a.append(ind).append("</cac:PostalAddress>\n");
        return a.toString();
    }

    static String amt(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).toPlainString(); }

    static String amt3(BigDecimal v) { return v.setScale(3, RoundingMode.HALF_UP).toPlainString(); }

    static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }

    private static String nz(String v, String d) { return v == null || v.isBlank() ? d : v; }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;");
    }
}