package com.baramej.fawtara.testbed;

import com.baramej.fawtara.tdd.TddSubmissionService;
import com.helger.datetime.xml.XMLOffsetDateTime;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppol.security.PeppolTrustedCA;
import com.helger.peppol.sml.ESML;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.phase4.crypto.IAS4CryptoFactory;
import com.helger.phase4.ebms3header.Ebms3SignalMessage;
import com.helger.phase4.incoming.IAS4IncomingMessageMetadata;
import com.helger.phase4.incoming.IAS4IncomingMessageState;
import com.helger.phase4.peppol.Phase4PeppolSender;
import com.helger.phase4.sender.EAS4UserMessageSendResult;
import com.helger.smpclient.peppol.SMPClientReadOnly;
import com.helger.smpclient.url.PeppolNaptrURLProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Clean-room invoice submission controller for Testbed certification.
 * Generates a fresh valid PINT OM 1.0.1 invoice and matching TDD,
 * sends both to the Testbed, and waits for MLS responses.
 *
 * POST /testbed/v2/submit-invoice
 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class TestbedSubmissionV2Controller {

    private final IAS4CryptoFactory as4CryptoFactory;
    private final TddSubmissionService tddSubmissionService;

    private static final PeppolIdentifierFactory IDF = PeppolIdentifierFactory.INSTANCE;

    // Our AP
    private static final String AP_SCHEME  = "0248";
    private static final String AP_VALUE   = "POM001182";
    private static final String AP_SEAT_ID = "POM001182";
    private static final String MLS_VALUE  = "001182";

    // Testbed C3 (invoice receiver)
    private static final String C3_SCHEME = "9922";
    private static final String C3_VALUE  = "OPTBCNTRLP1007";

    // UUIDv5 namespace for Invoice UUID (per Oman Solution Architecture)
    private static final String UUID_V5_NAMESPACE = "e0bc4ac8-b025-46e5-a76d-0c893fc3027e";

    // Fixed test data
    private static final String SELLER_VATIN = "OM1112345678";
    private static final String SELLER_NAME  = "Baramej Technology LLC";
    private static final String BUYER_VATIN  = "OM1187654321";
    private static final String BUYER_NAME   = "Test Buyer LLC";
    private static final String CURRENCY     = "OMR";

    @PostMapping("/testbed/v2/submit-invoice")
    public String submitInvoice() throws Exception {
        org.apache.xml.security.Init.init();

        // ── Generate invoice identifiers ─────────────────────────
        String invoiceNumber = "TESTBED-INV-" + System.currentTimeMillis();
        String issueDate     = LocalDate.now().toString();
        String issueTime     = "10:00:00";

        // Tax amounts (OMR, must be consistent: taxExcl + taxAmt = taxIncl)
        // Using simple round numbers to avoid decimal rule violations
        String taxExcl = "500.00";
        String taxAmt  = "25.00";
        String taxIncl = "525.00";

        // UUID v5 for Invoice (BTOM-002)
        // Input: {schemeId} {sellerVatin} {typeCode} {invoiceNumber} {issueDate} {taxExcl} {taxIncl}
        // UUID v5: matches UuidV5Stage — 6 fields: schemeID sellerVATIN typeCode invoiceNumber issueDate IBT-110(taxAmt)
        String uuidV5Input = AP_SCHEME + " " + SELLER_VATIN + " 380 " + invoiceNumber
                + " " + issueDate + " " + taxAmt;
        log.info("UUID v5 INPUT STRING: \\'{}\\' (length={})", uuidV5Input, uuidV5Input.length());
        String invoiceUuidV5 = generateUuidV5(UUID_V5_NAMESPACE, uuidV5Input);
        String tddUuid = UUID.randomUUID().toString();

        log.info("Invoice number: {}, UUID v5: {}, TDD UUID: {}",
                invoiceNumber, invoiceUuidV5, tddUuid);

        // ── Build Invoice XML ────────────────────────────────────
        String invoiceXml = buildInvoiceXml(invoiceNumber, invoiceUuidV5,
                issueDate, issueTime, taxExcl, taxAmt, taxIncl);

        log.info("Invoice XML built ({} bytes)", invoiceXml.length());

        // ── Build TDD XML ────────────────────────────────────────
        String tddXml = buildTddXml(tddUuid, invoiceUuidV5, invoiceNumber,
                issueDate, issueTime, invoiceXml, taxExcl, taxAmt);

        log.info("TDD XML built ({} bytes)", tddXml.length());

        // ── Parse invoice to DOM element ─────────────────────────
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document invoiceDoc = dbf.newDocumentBuilder()
                .parse(new ByteArrayInputStream(invoiceXml.getBytes(StandardCharsets.UTF_8)));
        Element invoiceElement = invoiceDoc.getDocumentElement();

        // ── Build SBDH for invoice ───────────────────────────────
        IParticipantIdentifier apPid = IDF.createParticipantIdentifierWithDefaultScheme(AP_SCHEME + ":" + AP_VALUE);
        IParticipantIdentifier c3Pid = IDF.createParticipantIdentifierWithDefaultScheme(C3_SCHEME + ":" + C3_VALUE);

        PeppolSBDHData invoiceSBDH = new PeppolSBDHData(IDF);
        invoiceSBDH.setSender(apPid.getScheme(), apPid.getValue());
        invoiceSBDH.setReceiver(c3Pid.getScheme(), c3Pid.getValue());
        invoiceSBDH.setDocumentType(IDF.createDocumentTypeIdentifier(
                "peppol-doctype-wildcard",
                "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##urn:peppol:pint:billing-1@om-1::2.1"));
        invoiceSBDH.setProcess("cenbii-procid-ubl", "urn:peppol:bis:billing");
        invoiceSBDH.setStandard("urn:oasis:names:specification:ubl:schema:xsd:Invoice-2");
        invoiceSBDH.setTypeVersion("2.1");
        invoiceSBDH.setType("Invoice");
        invoiceSBDH.setInstanceIdentifier(invoiceUuidV5);
        invoiceSBDH.setCountryC1("OM");
        invoiceSBDH.setMLSType(com.helger.peppol.sbdh.EPeppolMLSType.ALWAYS_SEND);
        invoiceSBDH.setMLSToScheme("0242");
        invoiceSBDH.setMLSToValue("0242:" + MLS_VALUE);
        invoiceSBDH.setCreationDateAndTime(XMLOffsetDateTime.of(OffsetDateTime.now()));
        invoiceSBDH.setBusinessMessageNoClone(invoiceElement);

        KeyStore trustStore = buildSmpTrustStore();
        SMPClientReadOnly smpC3 = new SMPClientReadOnly(
                PeppolNaptrURLProvider.INSTANCE, c3Pid, ESML.DIGIT_TEST);
        smpC3.setTrustStore(trustStore);

        // ── Send Invoice to C3 ───────────────────────────────────
        log.info("Sending Invoice to C3 ({}:{})", C3_SCHEME, C3_VALUE);
        log.info("Invoice XML:\n{}", invoiceXml);
        EAS4UserMessageSendResult invoiceResult = Phase4PeppolSender.sbdhBuilder()
                .cryptoFactory(as4CryptoFactory)
                .payloadAndMetadata(invoiceSBDH)
                .receiverParticipantID(c3Pid)
                .smpClient(smpC3)
                .senderPartyID(AP_SEAT_ID)
                .countryC1("OM")
                .checkReceiverAPCertificate(false)
                .signalMsgConsumer((Ebms3SignalMessage sig,
                                    IAS4IncomingMessageMetadata meta,
                                    IAS4IncomingMessageState state) -> {
                    if (sig.getError() != null && !sig.getError().isEmpty()) {
                        sig.getError().forEach(e -> log.error(
                                "Invoice MLS error — code: {}, detail: {}",
                                e.getErrorCode(), e.getErrorDetail()));
                    } else {
                        log.info("Invoice MLS receipt OK ✅");
                    }
                })
                .sendMessageAndCheckForReceipt();

        log.info("Invoice send result: {}", invoiceResult);

        if (!invoiceResult.isSuccess()) {
            return "❌ Invoice send FAILED: " + invoiceResult;
        }

        log.info("Waiting 2s before sending TDD...");
        Thread.sleep(2000);

        // ── Send TDD to C5 ───────────────────────────────────────
        log.info("Sending TDD to C5");
        log.info("TDD CORRELATION — invoiceUuidV5 (in TDD ReportedDocument/UUID): {}", invoiceUuidV5);
        log.info("TDD CORRELATION — tddUuid (SBDH instanceId): {}", tddUuid);
        log.info("TDD CORRELATION — invoice SBDH instanceId was: {}", invoiceUuidV5);
        boolean tddSent = tddSubmissionService.sendTddToTaxAuthority(tddXml, tddUuid);

        if (!tddSent) {
            return "✅ Invoice sent OK — ❌ TDD FAILED";
        }

        return "✅ SUCCESS — Invoice: " + invoiceResult + " | TDD: sent OK"
                + "\n  Invoice UUID: " + invoiceUuidV5
                + "\n  TDD UUID: " + tddUuid;
    }

    // ── Invoice XML builder ──────────────────────────────────────────────────

    private String buildInvoiceXml(String invoiceNumber, String invoiceUuid,
                                   String issueDate, String issueTime,
                                   String taxExcl, String taxAmt, String taxIncl) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
"<Invoice xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:Invoice-2\" xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\" xmlns:cec=\"urn:oasis:names:specification:ubl:schema:xsd:CommonExtensionComponents-2\" xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\">\n" +
"  <cbc:CustomizationID>urn:peppol:pint:billing-1@om-1</cbc:CustomizationID>\n" +
"  <cbc:ProfileID>urn:peppol:bis:billing</cbc:ProfileID>\n" +
"  <cbc:ID>" + invoiceNumber + "</cbc:ID>\n" +
"  <cbc:UUID>" + invoiceUuid + "</cbc:UUID>\n" +
"  <cbc:IssueDate>" + issueDate + "</cbc:IssueDate>\n" +
"  <cbc:IssueTime>" + issueTime + "</cbc:IssueTime>\n" +
"  <cbc:InvoiceTypeCode name=\"10000000000000000000\">380</cbc:InvoiceTypeCode>\n" +
"  <cbc:DocumentCurrencyCode>OMR</cbc:DocumentCurrencyCode>\n" +
"  <cac:AccountingSupplierParty>\n" +
"    <cac:Party>\n" +
"      <cbc:EndpointID schemeID=\"0248\">OM1112345678</cbc:EndpointID>\n" +
"      <cac:PartyName>\n" +
"        <cbc:Name>Business and Digital Technology Center LLC</cbc:Name>\n" +
"      </cac:PartyName>\n" +
"      <cac:PostalAddress>\n" +
"        <cbc:StreetName>Way 3012</cbc:StreetName>\n" +
"        <cbc:AdditionalStreetName>Al Khuwair</cbc:AdditionalStreetName>\n" +
"        <cbc:CityName>Muscat</cbc:CityName>\n" +
"        <cbc:PostalZone>133</cbc:PostalZone>\n" +
"        <cac:AddressLine>\n" +
"          <cbc:Line>Muscat North</cbc:Line>\n" +
"        </cac:AddressLine>\n" +
"        <cac:Country>\n" +
"          <cbc:IdentificationCode>OM</cbc:IdentificationCode>\n" +
"        </cac:Country>\n" +
"      </cac:PostalAddress>\n" +
"      <cac:PartyTaxScheme>\n" +
"        <cbc:CompanyID>OM1112345678</cbc:CompanyID>\n" +
"        <cac:TaxScheme>\n" +
"          <cbc:ID>VAT</cbc:ID>\n" +
"        </cac:TaxScheme>\n" +
"      </cac:PartyTaxScheme>\n" +
"      <cac:PartyLegalEntity>\n" +
"        <cbc:RegistrationName>Business and Digital Technology Center LLC</cbc:RegistrationName>\n" +
"      </cac:PartyLegalEntity>\n" +
"      <cac:Contact>\n" +
"        <cbc:Telephone>+96891239212</cbc:Telephone>\n" +
"        <cbc:ElectronicMail>suaz@baramej.om</cbc:ElectronicMail>\n" +
"      </cac:Contact>\n" +
"    </cac:Party>\n" +
"  </cac:AccountingSupplierParty>\n" +
"  <cac:AccountingCustomerParty>\n" +
"    <cac:Party>\n" +
"      <cbc:EndpointID schemeID=\"0248\">OM1187654321</cbc:EndpointID>\n" +
"      <cac:PartyName>\n" +
"        <cbc:Name>Testbed Receiver</cbc:Name>\n" +
"      </cac:PartyName>\n" +
"      <cac:PostalAddress>\n" +
"        <cbc:StreetName>Testbed Street</cbc:StreetName>\n" +
"        <cbc:AdditionalStreetName>Floor 1</cbc:AdditionalStreetName>\n" +
"        <cbc:CityName>Muscat</cbc:CityName>\n" +
"        <cbc:PostalZone>113</cbc:PostalZone>\n" +
"        <cac:AddressLine>\n" +
"          <cbc:Line>Building</cbc:Line>\n" +
"        </cac:AddressLine>\n" +
"        <cac:Country>\n" +
"          <cbc:IdentificationCode>OM</cbc:IdentificationCode>\n" +
"        </cac:Country>\n" +
"      </cac:PostalAddress>\n" +
"      <cac:PartyTaxScheme>\n" +
"        <cbc:CompanyID>OM1187654321</cbc:CompanyID>\n" +
"        <cac:TaxScheme>\n" +
"          <cbc:ID>VAT</cbc:ID>\n" +
"        </cac:TaxScheme>\n" +
"      </cac:PartyTaxScheme>\n" +
"      <cac:PartyLegalEntity>\n" +
"        <cbc:RegistrationName>Testbed Receiver</cbc:RegistrationName>\n" +
"      </cac:PartyLegalEntity>\n" +
"    </cac:Party>\n" +
"  </cac:AccountingCustomerParty>\n" +
"  <cac:Delivery>\n" +
"    <cac:DeliveryLocation>\n" +
"      <cac:Address>\n" +
"        <cac:Country>\n" +
"          <cbc:IdentificationCode>OM</cbc:IdentificationCode>\n" +
"        </cac:Country>\n" +
"      </cac:Address>\n" +
"    </cac:DeliveryLocation>\n" +
"  </cac:Delivery>\n" +
"  <cac:TaxTotal>\n" +
"    <cbc:TaxAmount currencyID=\"OMR\">25.00</cbc:TaxAmount>\n" +
"    <cac:TaxSubtotal>\n" +
"      <cbc:TaxableAmount currencyID=\"OMR\">500.00</cbc:TaxableAmount>\n" +
"      <cbc:TaxAmount currencyID=\"OMR\">25.00</cbc:TaxAmount>\n" +
"      <cac:TaxCategory>\n" +
"        <cbc:ID>S</cbc:ID>\n" +
"        <cbc:Percent>5.00</cbc:Percent>\n" +
"        <cac:TaxScheme>\n" +
"          <cbc:ID>VAT</cbc:ID>\n" +
"        </cac:TaxScheme>\n" +
"      </cac:TaxCategory>\n" +
"    </cac:TaxSubtotal>\n" +
"  </cac:TaxTotal>\n" +
"  <cac:LegalMonetaryTotal>\n" +
"    <cbc:LineExtensionAmount currencyID=\"OMR\">500.00</cbc:LineExtensionAmount>\n" +
"    <cbc:TaxExclusiveAmount currencyID=\"OMR\">500.00</cbc:TaxExclusiveAmount>\n" +
"    <cbc:TaxInclusiveAmount currencyID=\"OMR\">525.00</cbc:TaxInclusiveAmount>\n" +
"    <cbc:PayableAmount currencyID=\"OMR\">525.00</cbc:PayableAmount>\n" +
"  </cac:LegalMonetaryTotal>\n" +
"  <cac:InvoiceLine>\n" +
"    <cbc:ID>1</cbc:ID>\n" +
"    <cbc:InvoicedQuantity unitCode=\"HUR\">10.000</cbc:InvoicedQuantity>\n" +
"    <cbc:LineExtensionAmount currencyID=\"OMR\">500.000</cbc:LineExtensionAmount>\n" +
"    <cac:Item>\n" +
"      <cbc:Name>Software Development Services</cbc:Name>\n" +
"      <cac:AdditionalItemIdentification>\n" +
"        <cbc:ID schemeName=\"CC\">620101</cbc:ID>\n" +
"      </cac:AdditionalItemIdentification>\n" +
"      <cac:ItemSpecificationDocumentReference>\n" +
"        <cbc:ID schemeName=\"MP\">72000000</cbc:ID>\n" +
"        <cbc:DocumentTypeCode>S</cbc:DocumentTypeCode>\n" +
"      </cac:ItemSpecificationDocumentReference>\n" +
"      <cac:CommodityClassification>\n" +
"        <cbc:ItemClassificationCode listID=\"MP\">72000000</cbc:ItemClassificationCode>\n" +
"      </cac:CommodityClassification>\n" +
"      <cac:ClassifiedTaxCategory>\n" +
"        <cbc:ID>S</cbc:ID>\n" +
"        <cbc:Percent>5.00</cbc:Percent>\n" +
"        <cac:TaxScheme>\n" +
"          <cbc:ID>VAT</cbc:ID>\n" +
"        </cac:TaxScheme>\n" +
"      </cac:ClassifiedTaxCategory>\n" +
"      <cac:AdditionalItemProperty>\n" +
"        <cbc:Name>BTOM-019</cbc:Name>\n" +
"        <cbc:Value>S</cbc:Value>\n" +
"      </cac:AdditionalItemProperty>\n" +
"    </cac:Item>\n" +
"    <cac:Price>\n" +
"      <cbc:PriceAmount currencyID=\"OMR\">50.000</cbc:PriceAmount>\n" +
"    </cac:Price>\n" +
"    <cac:ItemPriceExtension>\n" +
"      <cbc:Amount currencyID=\"OMR\">525.00</cbc:Amount>\n" +
"      <cac:TaxTotal>\n" +
"        <cbc:TaxAmount currencyID=\"OMR\">25.00</cbc:TaxAmount>\n" +
"      </cac:TaxTotal>\n" +
"    </cac:ItemPriceExtension>\n" +
"  </cac:InvoiceLine>\n" +
"</Invoice>\n";
    }


    // ── TDD XML builder ──────────────────────────────────────────────────────

    private String buildTddXml(String tddUuid, String invoiceUuidV5,
                               String invoiceNumber, String issueDate,
                               String issueTime, String invoiceXml,
                               String taxExcl, String taxAmt) {
        OffsetDateTime now = OffsetDateTime.now();
        String tddDate = now.toLocalDate().toString();
        String tddTime = String.format("%02d:%02d:%02dZ",
                now.getHour(), now.getMinute(), now.getSecond());
        String txnTime = issueTime.endsWith("Z") ? issueTime : issueTime + "Z";

        // Strip XML declaration from invoice for embedding (not used in stub)
        // String embedded = invoiceXml.replaceFirst("(?s)^<[?]xml[^?]*[?]>\\s*", "").trim();

        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
"<pxs:TaxData\n" +
"  xmlns:pxs=\"urn:peppol:schema:om-taxdata:1.0\"\n" +
"  xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\"\n" +
"  xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\"\n" +
"  xmlns:cec=\"urn:oasis:names:specification:ubl:schema:xsd:CommonExtensionComponents-2\">\n" +
"  <cbc:CustomizationID>urn:peppol:taxdata:om-1</cbc:CustomizationID>\n" +
"  <cbc:ProfileID>urn:peppol:taxreporting</cbc:ProfileID>\n" +
"  <cbc:UUID>" + tddUuid + "</cbc:UUID>\n" +
"  <cbc:IssueDate>" + tddDate + "</cbc:IssueDate>\n" +
"  <cbc:IssueTime>" + tddTime + "</cbc:IssueTime>\n" +
"  <pxs:DocumentTypeCode>S</pxs:DocumentTypeCode>\n" +
"  <pxs:DocumentScope>D</pxs:DocumentScope>\n" +
"  <pxs:ReporterRole>01</pxs:ReporterRole>\n" +
// ReportingParty = seller VATIN (numeric, no OM prefix, schemeID 0248)
"  <pxs:ReportingParty>\n" +
"    <cbc:EndpointID schemeID=\"0242\">001182</cbc:EndpointID>\n" +
"  </pxs:ReportingParty>\n" +
// ReceivingParty = Testbed C5 Tax Authority (schemeID 0242)
"  <pxs:ReceivingParty>\n" +
"    <cbc:EndpointID schemeID=\"0242\">000006-TESTBED.3001</cbc:EndpointID>\n" +
"  </pxs:ReceivingParty>\n" +
// ReportersRepresentative = our MLS_VALUE (001182)
"  <pxs:ReportersRepresentative>\n" +
"    <cac:PartyIdentification>\n" +
"      <cbc:ID schemeID=\"0242\">001182</cbc:ID>\n" +
"    </cac:PartyIdentification>\n" +
"  </pxs:ReportersRepresentative>\n" +
"  <pxs:ReportedTransaction>\n" +
"    <cbc:IssueDate>" + tddDate + "</cbc:IssueDate>\n" +
"    <cbc:IssueTime>" + tddTime + "</cbc:IssueTime>\n" +
"    <pxs:ReportedDocument>\n" +
"      <cbc:CustomizationID>urn:peppol:pint:billing-1@om-1</cbc:CustomizationID>\n" +
"      <cbc:ProfileID>urn:peppol:bis:billing</cbc:ProfileID>\n" +
"      <cbc:ID>" + invoiceNumber + "</cbc:ID>\n" +
"      <cbc:UUID>" + invoiceUuidV5 + "</cbc:UUID>\n" +
"      <cbc:IssueDate>" + issueDate + "</cbc:IssueDate>\n" +
"      <cbc:IssueTime>" + txnTime + "</cbc:IssueTime>\n" +
"      <pxs:DocumentTypeCode>380</pxs:DocumentTypeCode>\n" +
"      <cbc:DocumentCurrencyCode>OMR</cbc:DocumentCurrencyCode>\n" +
"      <cac:AccountingSupplierParty>\n" +
// AdditionalAccountID = Seller UUID (BTOM-004) — use invoiceUuidV5 as seller UUID
"        <cbc:AdditionalAccountID>" + invoiceUuidV5 + "</cbc:AdditionalAccountID>\n" +
"        <cac:Party>\n" +
"          <cac:PartyTaxScheme>\n" +
"            <cbc:CompanyID>OM1112345678</cbc:CompanyID>\n" +
"            <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n" +
"          </cac:PartyTaxScheme>\n" +
"          <cac:PartyLegalEntity>\n" +
"            <cbc:RegistrationName>Business and Digital Technology Center LLC</cbc:RegistrationName>\n" +
"          </cac:PartyLegalEntity>\n" +
"        </cac:Party>\n" +
"      </cac:AccountingSupplierParty>\n" +
"      <cac:AccountingCustomerParty>\n" +
"        <cac:Party>\n" +
"          <cac:PartyTaxScheme>\n" +
"            <cbc:CompanyID>OM1187654321</cbc:CompanyID>\n" +
"            <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n" +
"          </cac:PartyTaxScheme>\n" +
"          <cac:PartyLegalEntity>\n" +
"            <cbc:RegistrationName>Testbed Receiver</cbc:RegistrationName>\n" +
"          </cac:PartyLegalEntity>\n" +
"        </cac:Party>\n" +
"      </cac:AccountingCustomerParty>\n" +
"      <cac:TaxTotal>\n" +
"        <cbc:TaxAmount currencyID=\"OMR\">25.00</cbc:TaxAmount>\n" +
"      </cac:TaxTotal>\n" +
"      <pxs:MonetaryTotal>\n" +
"        <cbc:TaxExclusiveAmount currencyID=\"OMR\">500.00</cbc:TaxExclusiveAmount>\n" +
"      </pxs:MonetaryTotal>\n" +
"    </pxs:ReportedDocument>\n" +
"    <pxs:SourceDocument>\n" +
"      <cec:ExtensionContent>\n" +
"        <ubl:Invoice xmlns:ubl=\"urn:oasis:names:specification:ubl:schema:xsd:Invoice-2\">\n" +
"          <!-- Source invoice " + invoiceNumber + " (InvoiceTypeCode 380) -->\n" +
"        </ubl:Invoice>\n" +
"      </cec:ExtensionContent>\n" +
"    </pxs:SourceDocument>\n" +
"  </pxs:ReportedTransaction>\n" +
"</pxs:TaxData>\n";
    }


    // ── UUID v5 generator ────────────────────────────────────────────────────

    private String generateUuidV5(String namespaceUuid, String name) {
        try {
            java.util.UUID ns = java.util.UUID.fromString(namespaceUuid);
            byte[] nsBytes = uuidToBytes(ns);
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            byte[] combined = new byte[nsBytes.length + nameBytes.length];
            System.arraycopy(nsBytes, 0, combined, 0, nsBytes.length);
            System.arraycopy(nameBytes, 0, combined, nsBytes.length, nameBytes.length);
            java.security.MessageDigest sha1 =
                    java.security.MessageDigest.getInstance("SHA-1");
            byte[] hash = sha1.digest(combined);
            hash[6] &= 0x0f;
            hash[6] |= 0x50; // version 5
            hash[8] &= 0x3f;
            hash[8] |= 0x80; // variant
            return String.format(
                    "%08x-%04x-%04x-%04x-%012x",
                    bytesToLong(hash, 0, 4),
                    bytesToLong(hash, 4, 2),
                    bytesToLong(hash, 6, 2),
                    bytesToLong(hash, 8, 2),
                    bytesToLong(hash, 10, 6));
        } catch (Exception e) {
            log.error("UUID v5 generation failed", e);
            return UUID.randomUUID().toString();
        }
    }

    private byte[] uuidToBytes(UUID uuid) {
        byte[] b = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) b[i]     = (byte)(msb >>> (56 - i*8));
        for (int i = 0; i < 8; i++) b[i + 8] = (byte)(lsb >>> (56 - i*8));
        return b;
    }

    private long bytesToLong(byte[] b, int offset, int len) {
        long v = 0;
        for (int i = 0; i < len; i++) v = (v << 8) | (b[offset + i] & 0xff);
        return v;
    }

    private KeyStore buildSmpTrustStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        int i = 0;
        for (X509Certificate cert : PeppolTrustedCA.peppolTestSMP()
                .getAllTrustedAPCertificates().getAllTrustedCACertificates()) {
            ks.setCertificateEntry("smp-ca-" + (i++), cert);
        }
        return ks;
    }
}
