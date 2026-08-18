package com.baramej.fawtara.tdd;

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
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Sends a built TDD ApplicationResponse to the Tax Authority (C5).
 * Extracted from TestbedInvoiceSubmissionController Step 2 so both the
 * outbound-invoice test flow and the inbound-invoice-reception flow
 * (As4IncomingHandler) share one send path.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TddSubmissionService {

    private final IAS4CryptoFactory as4CryptoFactory;

    private static final PeppolIdentifierFactory IDF = PeppolIdentifierFactory.INSTANCE;

    private static final String AP_SCHEME  = "0248";
    private static final String AP_VALUE   = "POM001182";
    private static final String AP_SEAT_ID = "POM001182";
    private static final String MLS_VALUE  = "001182";

    private static final String C5_SCHEME = "0242";
    private static final String C5_VALUE  = "000006-TESTBED.3001";

    private static final String PROCESS_TAX    = "urn:peppol:taxreporting";
    private static final String PROCESS_SCHEME = "cenbii-procid-ubl";

    /**
     * Sends a pre-built TDD XML string to C5. Returns true on success.
     * tddInstanceId — the SBDH instance identifier for this TDD transmission
     * (typically the tddUuid from TddBuilderService.TddResult).
     */
    public boolean sendTddToTaxAuthority(String tddXml, String tddInstanceId) throws Exception {
        org.apache.xml.security.Init.init();

        IParticipantIdentifier apPid = IDF.createParticipantIdentifierWithDefaultScheme(AP_SCHEME + ":" + AP_VALUE);
        IParticipantIdentifier c5Pid = IDF.createParticipantIdentifierWithDefaultScheme(C5_SCHEME + ":" + C5_VALUE);

        if (apPid == null || c5Pid == null) {
            log.error("Failed to create participant identifiers — apPid: {}, c5Pid: {}", apPid, c5Pid);
            return false;
        }

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        DocumentBuilder db = dbf.newDocumentBuilder();

        KeyStore trustStore = buildSmpTrustStore();

        Document tddDoc = db.parse(new ByteArrayInputStream(tddXml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Element tddElement = tddDoc.getDocumentElement();

        PeppolSBDHData tddSBDH = new PeppolSBDHData(IDF);
        tddSBDH.setSender(apPid.getScheme(), apPid.getValue());
        tddSBDH.setReceiver(c5Pid.getScheme(), c5Pid.getValue());
        tddSBDH.setMLSType(com.helger.peppol.sbdh.EPeppolMLSType.ALWAYS_SEND);
        tddSBDH.setDocumentType(IDF.createDocumentTypeIdentifier(
                "busdox-docid-qns",
                "urn:peppol:schema:om-taxdata:1.0::TaxData##urn:peppol:taxdata:om-1::1.0"));
        tddSBDH.setProcess(PROCESS_SCHEME, PROCESS_TAX);
        tddSBDH.setStandard("urn:peppol:schema:om-taxdata:1.0");
        tddSBDH.setTypeVersion("1.0");
        tddSBDH.setType("TaxData");
        tddSBDH.setInstanceIdentifier(tddInstanceId != null ? tddInstanceId : UUID.randomUUID().toString());
        tddSBDH.setCountryC1("OM");
        tddSBDH.setMLSToScheme("0242");
        tddSBDH.setMLSToValue("0242:" + MLS_VALUE);
        tddSBDH.setCreationDateAndTime(XMLOffsetDateTime.of(OffsetDateTime.now()));
        tddSBDH.setBusinessMessageNoClone(tddElement);

        SMPClientReadOnly smpC5 = new SMPClientReadOnly(PeppolNaptrURLProvider.INSTANCE, c5Pid, ESML.DIGIT_TEST);
        smpC5.setTrustStore(trustStore);

        // ── Diagnostic logging ────────────────────────────────────
        log.info("TDD SEND — senderPid: {}::{}", apPid.getScheme(), apPid.getValue());
        log.info("TDD SEND — receiverPid: {}::{}", c5Pid.getScheme(), c5Pid.getValue());
        log.info("TDD SEND — instanceId (SBDH): {}", tddInstanceId);
        log.info("TDD SEND — docType: {}", "busdox-docid-qns::urn:peppol:schema:om-taxdata:1.0::TaxData##urn:peppol:taxdata:om-1::1.0");
        log.info("TDD SEND — process: {}::{}", PROCESS_SCHEME, PROCESS_TAX);
        log.info("TDD SEND — MLSToScheme: 0242, MLSToValue: 0242:{}", MLS_VALUE);
        log.info("TDD SEND — standard: urn:peppol:schema:om-taxdata:1.0, typeVersion: 1.0, type: TaxData");
        log.info("TDD XML being sent:\n{}", tddXml);
        // ─────────────────────────────────────────────────────────

        EAS4UserMessageSendResult tddResult;
        try {
            tddResult = Phase4PeppolSender.sbdhBuilder()
                    .cryptoFactory(as4CryptoFactory)
                    .payloadAndMetadata(tddSBDH)
                    .receiverParticipantID(c5Pid)
                    .smpClient(smpC5)
                    .senderPartyID(AP_SEAT_ID)
                    .countryC1("OM")
                    .checkReceiverAPCertificate(false)
                    .signalMsgConsumer(
                            (Ebms3SignalMessage sig, IAS4IncomingMessageMetadata meta, IAS4IncomingMessageState state) -> {
                                if (sig.getError() != null && !sig.getError().isEmpty()) {
                                    sig.getError().forEach(e ->
                                            log.error("TDD MLS error — code: {}, detail: {}, category: {}, origin: {}, " +
                                                            "refToMessageInError: {}, description: {}, shortDescription: {}",
                                                    e.getErrorCode(), e.getErrorDetail(), e.getCategory(), e.getOrigin(),
                                                    e.getRefToMessageInError(),
                                                    e.getDescription() != null ? e.getDescription().getValue() : null,
                                                    e.getShortDescription()));
                                } else {
                                    log.info("TDD MLS receipt OK ✅");
                                }
                            })
                    .sendMessageAndCheckForReceipt();
        } catch (Exception e) {
            log.error("TDD send threw exception — message: {}", e.getMessage(), e);
            Throwable cause = e.getCause();
            while (cause != null) {
                log.error("  caused by: {} — {}", cause.getClass().getName(), cause.getMessage());
                cause = cause.getCause();
            }
            throw e;
        }

        log.info("TDD send result: {}", tddResult);
        return tddResult.isSuccess();
    }

    private KeyStore buildSmpTrustStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        int i = 0;
        for (X509Certificate cert : PeppolTrustedCA.peppolTestSMP().getAllTrustedAPCertificates().getAllTrustedCACertificates()) {
            ks.setCertificateEntry("smp-ca-" + (i++), cert);
        }
        return ks;
    }
}