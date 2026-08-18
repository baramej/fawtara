package com.baramej.fawtara.tdd;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.uuid.OmInvoiceUuidV5;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;

import javax.xml.namespace.NamespaceContext;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Iterator;

/**
 * Builds a transient (non-persisted) Invoice from a received UBL Invoice
 * Element — used only for the receipt-side TDD flow.
 *
 * The Invoice UUID (BTOM-002) is RECOMPUTED from the received document rather
 * than copied from cbc:UUID, so the value we put in the TDD's
 * ReportedDocument/UUID always matches what C5 derives from the same document.
 * If the sender's cbc:UUID disagrees with our recomputation, that is logged.
 */
@Component
@Slf4j
public class ReceivedInvoiceExtractor {

    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    private static final String CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";

    private final XPath xpath;

    public ReceivedInvoiceExtractor() {
        this.xpath = XPathFactory.newInstance().newXPath();
        this.xpath.setNamespaceContext(new NamespaceContext() {
            @Override
            public String getNamespaceURI(String prefix) {
                if ("cbc".equals(prefix)) return CBC;
                if ("cac".equals(prefix)) return CAC;
                return null;
            }
            @Override
            public String getPrefix(String namespaceURI) { return null; }
            @Override
            public Iterator<String> getPrefixes(String namespaceURI) { return null; }
        });
    }

    public Invoice extractForTdd(Element invoiceRoot) {
        try {
            String declaredUuid  = text(invoiceRoot, "cbc:UUID");
            String invoiceNumber = text(invoiceRoot, "cbc:ID");
            String issueDateStr  = text(invoiceRoot, "cbc:IssueDate");
            String issueTimeStr  = text(invoiceRoot, "cbc:IssueTime");
            String currency      = text(invoiceRoot, "cbc:DocumentCurrencyCode");
            if (currency == null) currency = "OMR";

            // IBT-003 — Invoice or CreditNote type code
            String typeCode = text(invoiceRoot, "cbc:InvoiceTypeCode");
            if (typeCode == null) typeCode = text(invoiceRoot, "cbc:CreditNoteTypeCode");

            // IBT-034 / IBT-034-1 — seller electronic address and its scheme
            String sellerEndpointId = text(invoiceRoot,
                    "cac:AccountingSupplierParty/cac:Party/cbc:EndpointID");
            String sellerEndpointSchemeId = text(invoiceRoot,
                    "cac:AccountingSupplierParty/cac:Party/cbc:EndpointID/@schemeID");

            String sellerVatin = text(invoiceRoot,
                    "cac:AccountingSupplierParty/cac:Party/cac:PartyTaxScheme/cbc:CompanyID");
            String sellerName  = text(invoiceRoot,
                    "cac:AccountingSupplierParty/cac:Party/cac:PartyLegalEntity/cbc:RegistrationName");
            String sellerUuidRaw = text(invoiceRoot,
                    "cac:AccountingSupplierParty/cbc:AdditionalAccountID");

            String buyerVatin = text(invoiceRoot,
                    "cac:AccountingCustomerParty/cac:Party/cac:PartyTaxScheme/cbc:CompanyID");
            String buyerEndpointId = text(invoiceRoot,
                    "cac:AccountingCustomerParty/cac:Party/cbc:EndpointID");
            String buyerName = text(invoiceRoot,
                    "cac:AccountingCustomerParty/cac:Party/cac:PartyLegalEntity/cbc:RegistrationName");

            // Seller UUID (BTOM-004) is only valid for B2C — dummy buyer PID 997770000099 (IBR-173-OM)
            boolean isB2C = "997770000099".equals(buyerEndpointId);
            String sellerUuid = isB2C ? sellerUuidRaw : null;

            // ── Amounts: keep the LEXICAL strings from the document. These feed the
            //    UUIDv5 name, so re-formatting them would change the hash. ──────────
            String taxExclStr = text(invoiceRoot,
                    "cac:LegalMonetaryTotal/cbc:TaxExclusiveAmount");
            String taxInclStr = text(invoiceRoot,           // IBT-112
                    "cac:LegalMonetaryTotal/cbc:TaxInclusiveAmount");
            // Document-level TaxTotal in the document currency (not the line-level one)
            String taxAmtStr = text(invoiceRoot,
                    "cac:TaxTotal/cbc:TaxAmount[@currencyID='" + currency + "']");
            if (taxAmtStr == null) taxAmtStr = text(invoiceRoot, "cac:TaxTotal/cbc:TaxAmount");

            // ── Recompute BTOM-002 exactly as C5 will ─────────────────────────────
            String invoiceUuidV5 = OmInvoiceUuidV5.generate(
                    sellerEndpointSchemeId,
                    sellerEndpointId,
                    typeCode,
                    invoiceNumber,
                    issueDateStr,
                    taxAmtStr,
                    taxInclStr);

            if (declaredUuid != null && !declaredUuid.equalsIgnoreCase(invoiceUuidV5)) {
                log.warn("Received invoice cbc:UUID '{}' does not match recomputed UUIDv5 '{}' — " +
                                "using the recomputed value in the TDD (invoice number: {})",
                        declaredUuid, invoiceUuidV5, invoiceNumber);
            }

            Invoice invoice = Invoice.builder()
                    .invoiceUuid(invoiceUuidV5)
                    .invoiceUuidV5(invoiceUuidV5)
                    .invoiceNumber(invoiceNumber)
                    .invoiceTypeCode(typeCode)
                    .currencyCode(currency)
                    .issueDate(issueDateStr != null ? LocalDate.parse(issueDateStr) : LocalDate.now())
                    .issueTime(issueTimeStr)
                    .sellerVatin(sellerVatin)
                    .sellerName(sellerName)
                    .sellerUuid(sellerUuid)
                    .buyerVatin(buyerVatin)
                    .buyerName(buyerName)
                    .totalAmountWithoutTax(taxExclStr != null ? new BigDecimal(taxExclStr) : BigDecimal.ZERO)
                    .totalTaxAmount(taxAmtStr != null ? new BigDecimal(taxAmtStr) : BigDecimal.ZERO)
                    .build();

            log.info("Extracted received invoice for TDD — number: {}, uuidV5: {}, seller: {}, buyer: {}",
                    invoiceNumber, invoiceUuidV5, sellerVatin, buyerVatin);

            return invoice;
        } catch (Exception e) {
            log.error("Failed to extract invoice fields from received UBL document", e);
            throw new IllegalStateException("Could not extract invoice fields for TDD", e);
        }
    }

    private String text(Element root, String expr) throws Exception {
        String value = (String) xpath.evaluate(expr, root, XPathConstants.STRING);
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}

