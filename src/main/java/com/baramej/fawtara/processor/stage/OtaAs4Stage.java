package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.processor.ProcessingContext;
import com.baramej.fawtara.tdd.TddSubmissionService;
import com.helger.datetime.xml.XMLOffsetDateTime;
import com.helger.peppol.sbdh.EPeppolMLSType;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Stage 8 — Real AS4 submission to the Peppol network.
 *
 * Looks up the buyer's AP via SMP DNS (NAPTR), then sends
 * the signed invoice via AS4. No hardcoded endpoints.
 *
 * Sandbox:    ESML.DIGIT_TEST  (acc.edelivery.tech.ec.europa.eu)
 * Production: ESML.DIGIT_PRODUCTION (edelivery.tech.ec.europa.eu)
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OtaAs4Stage {

    private final IAS4CryptoFactory as4CryptoFactory;
    private final TddSubmissionService tddSubmissionService;

    private static final PeppolIdentifierFactory IDF =
            PeppolIdentifierFactory.INSTANCE;

    // Oman VATIN scheme for buyer/seller participant IDs
    private static final String OMAN_SCHEME = "0248";

    // Document type scheme
    private static final String DOCTYPE_SCHEME = "peppol-doctype-wildcard";
    private static final String PROCESS_SCHEME = "cenbii-procid-ubl";

    @Value("${fawtara.peppol.use-testbed:false}")
    private boolean useTestbed;

    @Value("${fawtara.peppol.testbed-receiver-scheme:9922}")
    private String testbedReceiverScheme;

    @Value("${fawtara.peppol.testbed-receiver-value:OPTBCNTRLP1007}")
    private String testbedReceiverValue;

    // Injected from application.yml — no hardcoding
    @Value("${fawtara.peppol.ap-seat-id}")
    private String apSeatId;           // e.g. POM001182

    @Value("${fawtara.peppol.mls-value}")
    private String mlsValue;           // e.g. 001182
     // true = DIGIT_TEST, false = production

    @Value("${fawtara.peppol.mock-clearance:false}")
    private boolean mockClearance;

    public void execute(ProcessingContext ctx) {
        Invoice invoice = ctx.getInvoice();
        String invoiceUuid = invoice.getInvoiceUuid();

        // Mock mode — for sandbox client testing without testbed dependency
        if (mockClearance) {
            String clearanceId = generateClearanceId(invoiceUuid);
            ctx.setClearanceId(clearanceId);
            log.info("Mock clearance — uuid: {}, clearanceId: {}",
                    invoiceUuid, clearanceId);
            return;
        }

        try {
            log.info("AS4 submission — uuid: {}, type: {}, "
                            + "buyer: {}, testbed: {}",
                    invoiceUuid, invoice.getInvoiceTypeCode(),
                    invoice.getBuyerVatin(), useTestbed);

            org.apache.xml.security.Init.init();

            // Sender = seller's VATIN
            IParticipantIdentifier senderPid = IDF
                    .createParticipantIdentifierWithDefaultScheme(
                            OMAN_SCHEME + ":" + invoice.getSellerVatin());

            // Receiver — testbed uses fixed C3, production uses buyer VATIN
            IParticipantIdentifier receiverPid;
            if (useTestbed) {
                receiverPid = IDF.createParticipantIdentifierWithDefaultScheme(
                        testbedReceiverScheme + ":" + testbedReceiverValue);
                log.info("Testbed mode — receiver: {}:{}",
                        testbedReceiverScheme, testbedReceiverValue);
            } else {
                receiverPid = IDF.createParticipantIdentifierWithDefaultScheme(
                        OMAN_SCHEME + ":" + invoice.getBuyerVatin());
            }

            log.info("Sender: {}, Receiver: {}",
                    senderPid.getURIEncoded(),
                    receiverPid.getURIEncoded());

            // Invoice type flags
            String typeCode       = invoice.getInvoiceTypeCode();
            boolean isCreditNote  = "381".equals(typeCode)
                    || "261".equals(typeCode);
            boolean isSelfBilling = "389".equals(typeCode)
                    || "261".equals(typeCode);

            String customization = isSelfBilling
                    ? "selfbilling-1@om-1" : "billing-1@om-1";
            String processId = isSelfBilling
                    ? "urn:peppol:bis:selfbilling"
                    : "urn:peppol:bis:billing";
            String docTypeId = isCreditNote
                    ? "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2"
                    + "::CreditNote##urn:peppol:pint:"
                    + customization + "::2.1"
                    : "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                    + "::Invoice##urn:peppol:pint:"
                    + customization + "::2.1";

            // Parse signed XML
            DocumentBuilderFactory dbf =
                    DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            Document doc = dbf.newDocumentBuilder().parse(
                    new ByteArrayInputStream(
                            ctx.getSignedXml()
                                    .getBytes(StandardCharsets.UTF_8)));
            Element invoiceElement = doc.getDocumentElement();

            // Build SBDH
            PeppolSBDHData sbdh = new PeppolSBDHData(IDF);
            sbdh.setSender(senderPid.getScheme(), senderPid.getValue());
            sbdh.setReceiver(receiverPid.getScheme(), receiverPid.getValue());
            sbdh.setDocumentType(IDF.createDocumentTypeIdentifier(
                    DOCTYPE_SCHEME, docTypeId));
            sbdh.setProcess(PROCESS_SCHEME, processId);
            sbdh.setStandard(isCreditNote
                    ? "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2"
                    : "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2");
            sbdh.setTypeVersion("2.1");
            sbdh.setType(isCreditNote ? "CreditNote" : "Invoice");
            sbdh.setInstanceIdentifier(
                    invoice.getInvoiceUuidV5() != null
                            ? invoice.getInvoiceUuidV5()
                            : invoiceUuid);
            sbdh.setCountryC1("OM");
            sbdh.setMLSType(EPeppolMLSType.ALWAYS_SEND);
            sbdh.setMLSToScheme("0242");
            sbdh.setMLSToValue("0242:" + mlsValue);
            sbdh.setCreationDateAndTime(
                    XMLOffsetDateTime.of(OffsetDateTime.now()));
            sbdh.setBusinessMessageNoClone(invoiceElement);

            // Build truststore first
            KeyStore trustStore = buildTrustStore();

            // SML selection
            ESML sml = useTestbed
                    ? ESML.DIGIT_TEST
                    : ESML.DIGIT_PRODUCTION;

            // SMP client — DNS lookup happens here
            SMPClientReadOnly smpClient = new SMPClientReadOnly(
                    PeppolNaptrURLProvider.INSTANCE,
                    receiverPid,
                    sml);
            smpClient.setTrustStore(trustStore);

            // Send
            EAS4UserMessageSendResult result =
                    Phase4PeppolSender.sbdhBuilder()
                            .cryptoFactory(as4CryptoFactory)
                            .payloadAndMetadata(sbdh)
                            .receiverParticipantID(receiverPid)
                            .smpClient(smpClient)
                            .senderPartyID(apSeatId)
                            .countryC1("OM")
                            .checkReceiverAPCertificate(false)
                            .signalMsgConsumer(
                                    (Ebms3SignalMessage sig,
                                     IAS4IncomingMessageMetadata meta,
                                     IAS4IncomingMessageState state) -> {
                                        if (sig.getError() != null
                                                && !sig.getError().isEmpty()) {
                                            sig.getError().forEach(e ->
                                                    log.error("MLS error — "
                                                                    + "code: {}, detail: {}",
                                                            e.getErrorCode(),
                                                            e.getErrorDetail()));
                                        } else {
                                            log.info("AS4 receipt OK ✅ — "
                                                    + "uuid: {}", invoiceUuid);
                                        }
                                    })
                            .sendMessageAndCheckForReceipt();

            log.info("AS4 result: {} — uuid: {}", result, invoiceUuid);

            if (!result.isSuccess()) {
                throw new RuntimeException("AS4 send failed: " + result);
            }

            // Send TDD
            if (ctx.getTddXml() != null) {
                log.info("Waiting 5s before TDD...");
                Thread.sleep(5000);
                String tddInstanceId = invoice.getTddUuid() != null
                        ? invoice.getTddUuid()
                        : java.util.UUID.randomUUID().toString();
                boolean tddSent = tddSubmissionService
                        .sendTddToTaxAuthority(
                                ctx.getTddXml(), tddInstanceId);
                log.info("TDD sent: {} — uuid: {}", tddSent, invoiceUuid);
            }

            String clearanceId = generateClearanceId(invoiceUuid);
            ctx.setClearanceId(clearanceId);
            log.info("Invoice CLEARED — uuid: {}, clearanceId: {}",
                    invoiceUuid, clearanceId);

        } catch (Exception e) {
            log.error("AS4 failed — uuid: {}, error: {}",
                    invoiceUuid, e.getMessage(), e);
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("OTA_FAILED");
            ctx.setFailureReason("AS4 submission failed: " + e.getMessage());
        }
    }

    private KeyStore buildTrustStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        int i = 0;
        // Use testbed or production trust anchors based on config
        var trustedCerts = useTestbed
                ? PeppolTrustedCA.peppolTestSMP()
                .getAllTrustedAPCertificates()
                .getAllTrustedCACertificates()
                : PeppolTrustedCA.peppolProductionSMP()
                .getAllTrustedAPCertificates()
                .getAllTrustedCACertificates();
        for (X509Certificate cert : trustedCerts) {
            ks.setCertificateEntry("ca-" + (i++), cert);
        }
        return ks;
    }

    private String generateClearanceId(String invoiceUuid) {
        String date = LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String uid = invoiceUuid.replace("-", "")
                .substring(0, 8).toUpperCase();
        return "OTA-" + date + "-" + uid;
    }
}