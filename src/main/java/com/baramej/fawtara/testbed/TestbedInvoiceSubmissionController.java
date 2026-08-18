package com.baramej.fawtara.testbed;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.storage.MinioService;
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

@RestController
@RequiredArgsConstructor
@Slf4j
public class TestbedInvoiceSubmissionController {

    private final IAS4CryptoFactory as4CryptoFactory;
    private final InvoiceRepository invoiceRepository;
    private final MinioService minioService;
    private final MinioProperties minioProperties;
    private final TddSubmissionService tddSubmissionService;   // ← added

    private static final PeppolIdentifierFactory IDF =
            PeppolIdentifierFactory.INSTANCE;

    private static final String AP_SCHEME  = "0248";
    private static final String AP_VALUE   = "POM001182";
    private static final String AP_SEAT_ID = "POM001182";
    private static final String MLS_VALUE  = "001182";

    private static final String C3_SCHEME = "9922";
    private static final String C3_VALUE  = "OPTBCNTRLP1007";

    private static final String PROCESS_BILLING = "urn:peppol:bis:billing";
    private static final String PROCESS_SELFBILLING = "urn:peppol:bis:selfbilling";
    private static final String PROCESS_SCHEME  = "cenbii-procid-ubl";

    @PostMapping("/testbed/submit-invoice/{invoiceUuid}")
    public String submitInvoice(
            @PathVariable String invoiceUuid) throws Exception {

        org.apache.xml.security.Init.init();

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

        IParticipantIdentifier apPid = IDF
                .createParticipantIdentifierWithDefaultScheme(
                        AP_SCHEME + ":" + AP_VALUE);
        IParticipantIdentifier c3Pid = IDF
                .createParticipantIdentifierWithDefaultScheme(
                        C3_SCHEME + ":" + C3_VALUE);

        if (apPid == null) return "❌ Failed to create AP participant identifier";
        if (c3Pid == null) return "❌ Failed to create C3 participant identifier";

        log.info("AP PID:  scheme={}, value={}", apPid.getScheme(), apPid.getValue());
        log.info("C3 PID:  scheme={}, value={}", c3Pid.getScheme(), c3Pid.getValue());

        byte[] invoiceXmlBytes = minioService.download(
                invoice.getMinioXmlKey(),
                minioProperties.getBucketXml());
        byte[] tddXmlBytes = minioService.download(
                invoice.getMinioTddKey(),
                minioProperties.getBucketXml());

        log.info("Loaded invoice XML: {} bytes, TDD: {} bytes",
                invoiceXmlBytes.length, tddXmlBytes.length);

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        DocumentBuilder db = dbf.newDocumentBuilder();

        KeyStore trustStore = buildSmpTrustStore();
        log.info("SMP truststore loaded — {} certificates", trustStore.size());

        // ════════════════════════════════════════════════════════════
        // STEP 1 — Send Invoice to Testbed C3
        // SBDH instanceIdentifier now uses the SAME v5 UUID that appears
        // inside the invoice's own cbc:UUID and in the TDD's
        // ReportedDocument/UUID — matching the working reception flow,
        // where all three references are structurally guaranteed to be
        // the same value. Previously this was v4 ("back to v4"), while
        // the invoice body + TDD reference used v5 — a mismatch that's
        // the leading suspect for the TDD-side -5001 internal error.
        // ════════════════════════════════════════════════════════════
        log.info("Step 1 — Sending Invoice to C3 ({}:{})", C3_SCHEME, C3_VALUE);

        Document invoiceDoc = db.parse(new ByteArrayInputStream(invoiceXmlBytes));
        Element invoiceElement = invoiceDoc.getDocumentElement();

        PeppolSBDHData invoiceSBDH = new PeppolSBDHData(IDF);

        invoiceSBDH.setSender(apPid.getScheme(), apPid.getValue());
        invoiceSBDH.setReceiver(c3Pid.getScheme(), c3Pid.getValue());

        String typeCode = invoice.getInvoiceTypeCode();
        boolean isCreditNote  = "381".equals(typeCode) || "261".equals(typeCode);
        boolean isSelfBilling = "389".equals(typeCode) || "261".equals(typeCode);

        String customizationSuffix = isSelfBilling ? "selfbilling-1@om-1" : "billing-1@om-1";

        invoiceSBDH.setDocumentType(
                IDF.createDocumentTypeIdentifier(
                        "peppol-doctype-wildcard",
                        isCreditNote
                                ? "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2::CreditNote##urn:peppol:pint:" + customizationSuffix + "::2.1"
                                : "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##urn:peppol:pint:" + customizationSuffix + "::2.1"));

        invoiceSBDH.setProcess(PROCESS_SCHEME, isSelfBilling ? PROCESS_SELFBILLING : PROCESS_BILLING);


        invoiceSBDH.setStandard(isCreditNote
                ? "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2"
                : "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2");
        invoiceSBDH.setTypeVersion("2.1");
        invoiceSBDH.setType(isCreditNote ? "CreditNote" : "Invoice");

        log.info("Invoice UUID v5 from entity: {}", invoice.getInvoiceUuidV5());
        invoiceSBDH.setInstanceIdentifier(invoice.getInvoiceUuidV5());   // ← changed from invoiceUuid (v4)

        invoiceSBDH.setCountryC1("OM");
        invoiceSBDH.setMLSType(com.helger.peppol.sbdh.EPeppolMLSType.ALWAYS_SEND);
        invoiceSBDH.setMLSToScheme("0242");
        invoiceSBDH.setMLSToValue("0242:" + MLS_VALUE);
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
                        .senderPartyID(AP_SEAT_ID)
                        .countryC1("OM")
                        .checkReceiverAPCertificate(false)
                        .signalMsgConsumer(
                                (Ebms3SignalMessage sig,
                                 IAS4IncomingMessageMetadata meta,
                                 IAS4IncomingMessageState state) -> {
                                    if (sig.getError() != null
                                            && !sig.getError().isEmpty()) {
                                        sig.getError().forEach(e ->
                                                log.error("Invoice MLS error — code: {}, detail: {}, " +
                                                                "category: {}, origin: {}, " +
                                                                "refToMessageInError: {}, description: {}, " +
                                                                "shortDescription: {}",
                                                        e.getErrorCode(),
                                                        e.getErrorDetail(),
                                                        e.getCategory(),
                                                        e.getOrigin(),
                                                        e.getRefToMessageInError(),
                                                        e.getDescription() != null ? e.getDescription().getValue() : null,
                                                        e.getShortDescription()));
                                    } else {
                                        log.info("Invoice MLS receipt OK ✅");
                                    }
                                })
                        .sendMessageAndCheckForReceipt();

        log.info("Invoice send result: {}", invoiceResult);

        if (!invoiceResult.isSuccess()) {
            return "❌ Invoice send FAILED: " + invoiceResult;
        }

        log.info("Waiting 5s for testbed to commit invoice before sending TDD...");
        Thread.sleep(5000);

        // ════════════════════════════════════════════════════════════
        // STEP 2 — Send TDD to Testbed C5
        // Now delegates to TddSubmissionService — the exact same path
        // proven working by the "Invoice reception" test — instead of
        // a separately hand-rolled AS4 send. Any future fix to that
        // path now applies to both flows automatically.
        // ════════════════════════════════════════════════════════════
        log.info("Step 2 — Sending TDD to C5 via TddSubmissionService");

        Document tddDoc = db.parse(new ByteArrayInputStream(tddXmlBytes));
        Element tddElement = tddDoc.getDocumentElement();

        javax.xml.transform.TransformerFactory tf =
                javax.xml.transform.TransformerFactory.newInstance();
        java.io.StringWriter sw = new java.io.StringWriter();
        tf.newTransformer().transform(
                new javax.xml.transform.dom.DOMSource(tddElement),
                new javax.xml.transform.stream.StreamResult(sw));
        String tddXml = sw.toString();

        String tddInstanceId = invoice.getTddUuid() != null
                ? invoice.getTddUuid()
                : java.util.UUID.randomUUID().toString();

        log.info("TDD being sent (post-DOM-parse):\n{}", tddXml);
        log.info("TDD instanceId: {}", tddInstanceId);

        boolean tddSent;
        try {
            tddSent = tddSubmissionService.sendTddToTaxAuthority(tddXml, tddInstanceId);
        } catch (Exception e) {
            log.error("TDD send threw exception — message: {}", e.getMessage(), e);
            return "✅ Invoice sent OK — TDD send threw exception: " + e.getMessage();
        }

        if (!tddSent) {
            return "✅ Invoice sent OK — TDD FAILED";
        }

        return "✅ SUCCESS — Invoice: " + invoiceResult + " | TDD: sent OK";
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