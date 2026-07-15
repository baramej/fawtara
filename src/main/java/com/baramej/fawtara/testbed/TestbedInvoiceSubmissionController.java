package com.baramej.fawtara.testbed;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.storage.MinioService;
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
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;

/**
 * Testbed Invoice Submission test case.
 *
 * Sends a cleared invoice + its TDD to the Testbed:
 *   Step 1: Invoice → 9922:OPTBCNTRLP1007 (Testbed C3)
 *   Step 2: TDD     → 0242:000006-TESTBED.3001 (Testbed C5)
 *
 * Usage:
 *   1. Submit invoice through normal pipeline → wait for CLEARED
 *   2. Start "Invoice Submission" test on testbed.peppol.org
 *   3. POST /testbed/submit-invoice/{invoiceUuid}
 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class TestbedInvoiceSubmissionController {

    private final IAS4CryptoFactory as4CryptoFactory;
    private final InvoiceRepository invoiceRepository;
    private final MinioService minioService;
    private final MinioProperties minioProperties;

    private static final PeppolIdentifierFactory IDF =
            PeppolIdentifierFactory.INSTANCE;

    // Our AP — ICD:value format, resolved with default scheme
    private static final String AP_SCHEME = "0248";
    private static final String AP_VALUE  = "001182";

    // Testbed C3 (invoice receiver)
    private static final String C3_SCHEME = "9922";
    private static final String C3_VALUE  = "OPTBCNTRLP1007";

    // Testbed C5 (TDD receiver)
    private static final String C5_SCHEME = "0242";
    private static final String C5_VALUE  = "000006-TESTBED.3001";

    // Processes
    private static final String PROCESS_BILLING = "urn:peppol:bis:billing";
    private static final String PROCESS_TAX     = "urn:peppol:taxreporting";
    private static final String PROCESS_SCHEME  = "cenbii-procid-ubl";

    @PostMapping("/testbed/submit-invoice/{invoiceUuid}")
    public String submitInvoice(
            @PathVariable String invoiceUuid) throws Exception {

        org.apache.xml.security.Init.init();

        // ── Load invoice ──────────────────────────────────────────
        Invoice invoice = invoiceRepository
                .findByInvoiceUuid(invoiceUuid)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Invoice not found: " + invoiceUuid));

        if (!"CLEARED".equals(invoice.getStatus())) {
            return "❌ Invoice is not CLEARED. Status: " + invoice.getStatus();
        }
        if (invoice.getMinioXmlKey() == null) {
            return "❌ No signed XML stored for invoice: " + invoiceUuid;
        }
        if (invoice.getMinioTddKey() == null) {
            return "❌ No TDD stored for invoice: " + invoiceUuid;
        }

        log.info("Submitting to Testbed — uuid: {}, number: {}",
                invoiceUuid, invoice.getInvoiceNumber());

        // ── Build participant identifiers ─────────────────────────
        // All PIDs must use the same factory method so the scheme
        // resolves to iso6523-actorid-upis — this is what Phase4
        // and SMPClientReadOnly expect.
        IParticipantIdentifier apPid = IDF
                .createParticipantIdentifierWithDefaultScheme(
                        AP_SCHEME + ":" + AP_VALUE);
        IParticipantIdentifier c3Pid = IDF
                .createParticipantIdentifierWithDefaultScheme(
                        C3_SCHEME + ":" + C3_VALUE);
        IParticipantIdentifier c5Pid = IDF
                .createParticipantIdentifierWithDefaultScheme(
                        C5_SCHEME + ":" + C5_VALUE);

        if (apPid == null) return "❌ Failed to create AP participant identifier";
        if (c3Pid == null) return "❌ Failed to create C3 participant identifier";
        if (c5Pid == null) return "❌ Failed to create C5 participant identifier";

        log.info("AP PID:  scheme={}, value={}", apPid.getScheme(), apPid.getValue());
        log.info("C3 PID:  scheme={}, value={}", c3Pid.getScheme(), c3Pid.getValue());
        log.info("C5 PID:  scheme={}, value={}", c5Pid.getScheme(), c5Pid.getValue());

        // ── Load documents from MinIO ─────────────────────────────
        byte[] invoiceXmlBytes = minioService.download(
                invoice.getMinioXmlKey(),
                minioProperties.getBucketXml());
        byte[] tddXmlBytes = minioService.download(
                invoice.getMinioTddKey(),
                minioProperties.getBucketXml());

        log.info("Loaded invoice XML: {} bytes, TDD: {} bytes",
                invoiceXmlBytes.length, tddXmlBytes.length);

        // ── Build DOM document builder ────────────────────────────
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        DocumentBuilder db = dbf.newDocumentBuilder();

        // ── Build SMP truststore ──────────────────────────────────
        KeyStore trustStore = buildSmpTrustStore();
        log.info("SMP truststore loaded — {} certificates", trustStore.size());


        // ════════════════════════════════════════════════════════════
        // STEP 1 — Send Invoice to Testbed C3
        // ════════════════════════════════════════════════════════════
        log.info("Step 1 — Sending Invoice to C3 ({}:{})", C3_SCHEME, C3_VALUE);

        Document invoiceDoc = db.parse(new ByteArrayInputStream(invoiceXmlBytes));
        Element invoiceElement = invoiceDoc.getDocumentElement();

        PeppolSBDHData invoiceSBDH = new PeppolSBDHData(IDF);

        // Use the resolved PID's scheme+value so PeppolSBDHData
        // correctly stores the SenderID as a participant identifier
        invoiceSBDH.setSender(apPid.getScheme(), apPid.getValue());
        invoiceSBDH.setReceiver(c3Pid.getScheme(), c3Pid.getValue());

        // Document type — wildcard exact match
        invoiceSBDH.setDocumentType(
                IDF.createDocumentTypeIdentifier(
                        "peppol-doctype-wildcard",
                        "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2" +
                                "::Invoice##urn:peppol:pint:billing-1@om-1::2.1"));

        invoiceSBDH.setProcess(PROCESS_SCHEME, PROCESS_BILLING);


        // Mandatory SBDH envelope fields
        invoiceSBDH.setStandard(
                "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2");
        invoiceSBDH.setTypeVersion("2.1");
        invoiceSBDH.setType("Invoice");
        invoiceSBDH.setInstanceIdentifier(invoiceUuid);

        invoiceSBDH.setCountryC1("OM");
        invoiceSBDH.setMLSType(com.helger.peppol.sbdh.EPeppolMLSType.ALWAYS_SEND);


        // Match the expectation: receiver 0242:POM001182
        invoiceSBDH.setMLSToScheme("0242");
        invoiceSBDH.setMLSToValue("0242:" + AP_VALUE ); // Resolves to 0242:POM001182
        invoiceSBDH.setCreationDateAndTime(
                XMLOffsetDateTime.of(OffsetDateTime.now()));
        invoiceSBDH.setBusinessMessageNoClone(invoiceElement);

        SMPClientReadOnly smpC3 = new SMPClientReadOnly(
                PeppolNaptrURLProvider.INSTANCE,
                c3Pid,
                ESML.DIGIT_TEST);
        smpC3.setTrustStore(trustStore);

        EAS4UserMessageSendResult invoiceResult =
                Phase4PeppolSender.sbdhBuilder()
                        .cryptoFactory(as4CryptoFactory)
                        .payloadAndMetadata(invoiceSBDH)
                        .receiverParticipantID(c3Pid)
                        .smpClient(smpC3)
                        .senderPartyID(AP_VALUE)
                        .countryC1("OM")
                        .checkReceiverAPCertificate(false)
                        .signalMsgConsumer(
                                (Ebms3SignalMessage sig,
                                 IAS4IncomingMessageMetadata meta,
                                 IAS4IncomingMessageState state) -> {
                                    if (sig.getError() != null
                                            && !sig.getError().isEmpty()) {
                                        sig.getError().forEach(e ->
                                                log.error("Invoice MLS error — " +
                                                                "code: {}, detail: {}",
                                                        e.getErrorCode(),
                                                        e.getErrorDetail()));
                                    } else {
                                        log.info("Invoice MLS receipt OK ✅");
                                    }
                                })
                        .sendMessageAndCheckForReceipt();

        log.info("Invoice send result: {}", invoiceResult);

        if (!invoiceResult.isSuccess()) {
            return "❌ Invoice send FAILED: " + invoiceResult;
        }

        // ════════════════════════════════════════════════════════════
        // STEP 2 — Send TDD to Testbed C5
        // ════════════════════════════════════════════════════════════
        log.info("Step 2 — Sending TDD to C5 ({}:{})", C5_SCHEME, C5_VALUE);

        Document tddDoc = db.parse(new ByteArrayInputStream(tddXmlBytes));
        Element tddElement = tddDoc.getDocumentElement();

        // --- DYNAMICALLY PATCH TDD CORRELATION REFERENCE ---
        // Under the 'TaxData' root namespace, find and update the referenced Invoice
        // ID and UUID so the testbed can correlate this TDD to the Invoice from Step 1.
        try {
            // 1. Update the Invoice UUID reference
            var invoiceUuidNodes = tddElement.getElementsByTagNameNS("urn:peppol:schema:om-taxdata:1.0", "InvoiceUUID");
            if (invoiceUuidNodes.getLength() > 0) {
                invoiceUuidNodes.item(0).setTextContent(invoiceUuid);
                log.info("Patched TDD InvoiceUUID to: {}", invoiceUuid);
            }

            // 2. Update the Invoice Number (ID) reference
            var invoiceIdNodes = tddElement.getElementsByTagNameNS("urn:peppol:schema:om-taxdata:1.0", "InvoiceID");
            if (invoiceIdNodes.getLength() > 0) {
                invoiceIdNodes.item(0).setTextContent(invoice.getInvoiceNumber());
                log.info("Patched TDD InvoiceID to: {}", invoice.getInvoiceNumber());
            }
        } catch (Exception e) {
            log.warn("Failed to patch TDD references. If the testbed fails to correlate, check XML namespaces.", e);
        }

        PeppolSBDHData tddSBDH = new PeppolSBDHData(IDF);

        tddSBDH.setSender(apPid.getScheme(), apPid.getValue());
        tddSBDH.setReceiver(c5Pid.getScheme(), c5Pid.getValue());
        tddSBDH.setMLSType(com.helger.peppol.sbdh.EPeppolMLSType.ALWAYS_SEND);

        // Document type — busdox exact match
        tddSBDH.setDocumentType(
                IDF.createDocumentTypeIdentifier(
                        "busdox-docid-qns",
                        "urn:peppol:schema:om-taxdata:1.0" +
                                "::TaxData##urn:peppol:taxdata:om-1::1.0"));

        tddSBDH.setProcess(PROCESS_SCHEME, PROCESS_TAX);

        // Mandatory SBDH envelope fields
        tddSBDH.setStandard("urn:peppol:schema:om-taxdata:1.0");
        tddSBDH.setTypeVersion("1.0");
        tddSBDH.setType("TaxData");

        // Generate a clean, unique UUID for the TDD SBDH itself
        String tddInstanceId = invoice.getTddUuid() != null
                ? invoice.getTddUuid()
                : java.util.UUID.randomUUID().toString(); // Use a true clean UUID if null
        tddSBDH.setInstanceIdentifier(tddInstanceId);

        tddSBDH.setCountryC1("OM");

        // Match the working MLS destination setup from Step 1
        tddSBDH.setMLSToScheme("0242");
        tddSBDH.setMLSToValue(AP_VALUE); // Resolves to 0242:POM001182

        tddSBDH.setCreationDateAndTime(
                XMLOffsetDateTime.of(OffsetDateTime.now()));
        tddSBDH.setBusinessMessageNoClone(tddElement);

        SMPClientReadOnly smpC5 = new SMPClientReadOnly(
                PeppolNaptrURLProvider.INSTANCE,
                c5Pid,
                ESML.DIGIT_TEST);
        smpC5.setTrustStore(trustStore);

        EAS4UserMessageSendResult tddResult =
                Phase4PeppolSender.sbdhBuilder()
                        .cryptoFactory(as4CryptoFactory)
                        .payloadAndMetadata(tddSBDH)
                        .receiverParticipantID(c5Pid)
                        .smpClient(smpC5)
                        .senderPartyID(AP_VALUE)
                        .countryC1("OM")
                        .checkReceiverAPCertificate(false)
                        .signalMsgConsumer(
                                (Ebms3SignalMessage sig,
                                 IAS4IncomingMessageMetadata meta,
                                 IAS4IncomingMessageState state) -> {
                                    if (sig.getError() != null
                                            && !sig.getError().isEmpty()) {
                                        sig.getError().forEach(e ->
                                                log.error("TDD MLS error — " +
                                                                "code: {}, detail: {}",
                                                        e.getErrorCode(),
                                                        e.getErrorDetail()));
                                    } else {
                                        log.info("TDD MLS receipt OK ✅");
                                    }
                                })
                        .sendMessageAndCheckForReceipt();

        log.info("TDD send result: {}", tddResult);

        if (!tddResult.isSuccess()) {
            return "✅ Invoice sent OK — TDD FAILED: " + tddResult;
        }

        return "✅ SUCCESS — Invoice: " + invoiceResult
                + " | TDD: " + tddResult;
    }

    private KeyStore buildSmpTrustStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        int i = 0;
        for (X509Certificate cert :
                PeppolTrustedCA.peppolTestSMP()
                        .getAllTrustedAPCertificates()
                        .getAllTrustedCACertificates()) {
            ks.setCertificateEntry("smp-ca-" + (i++), cert);
        }
        return ks;
    }
}