package com.baramej.fawtara.testbed;

import com.baramej.fawtara.processor.stage.SchematronStage;
import com.helger.diagnostics.error.IError;
import com.helger.diagnostics.error.level.EErrorLevel;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppol.sbdh.PeppolSBDHDataReader;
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
import com.helger.phive.api.execute.ValidationExecutionManager;
import com.helger.phive.api.executorset.IValidationExecutorSet;
import com.helger.phive.api.executorset.ValidationExecutorSetRegistry;
import com.helger.phive.api.result.ValidationResult;
import com.helger.phive.api.result.ValidationResultList;
import com.helger.phive.api.validity.IValidityDeterminator;
import com.helger.phive.peppol.pint.PeppolValidationPintOM;
import com.helger.phive.xml.source.IValidationSourceXML;
import com.helger.phive.xml.source.ValidationSourceXML;
import com.helger.smpclient.peppol.SMPClientReadOnly;
import com.helger.smpclient.url.PeppolNaptrURLProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Locale;

@RestController
@RequiredArgsConstructor
@Slf4j
public class TestbedSbdhSenderController {

    private final IAS4CryptoFactory as4CryptoFactory;

    // Schematron executor sets — same pattern as SchematronStage
    private static final IValidationExecutorSet<IValidationSourceXML>
            INVOICE_VES;
    private static final IValidationExecutorSet<IValidationSourceXML>
            CREDIT_NOTE_VES;
    private static final IValidationExecutorSet<IValidationSourceXML>
            SB_INVOICE_VES;
    private static final IValidationExecutorSet<IValidationSourceXML>
            SB_CREDIT_NOTE_VES;

    static {
        ValidationExecutorSetRegistry<IValidationSourceXML> registry =
                new ValidationExecutorSetRegistry<>();
        PeppolValidationPintOM.init(registry);
        INVOICE_VES = registry.getOfID(
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_INVOICE_1_0_1);
        CREDIT_NOTE_VES = registry.getOfID(
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_CREDIT_NOTE_1_0_1);
        SB_INVOICE_VES = registry.getOfID(
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_SB_INVOICE_1_0_1);
        SB_CREDIT_NOTE_VES = registry.getOfID(
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_SB_CREDIT_NOTE_1_0_1);
    }

    @PostMapping("/testbed/send")
    public String send(@RequestParam String filePath) throws Exception {

        org.apache.xml.security.Init.init();

        byte[] sbdBytes = Files.readAllBytes(Path.of(filePath));
        log.info("Loaded SBD: {}, size: {} bytes", filePath, sbdBytes.length);

        // ── Parse SBDH ────────────────────────────────────────────
        PeppolSBDHData sbdhData = new PeppolSBDHDataReader(
                PeppolIdentifierFactory.INSTANCE)
                .extractData(new ByteArrayInputStream(sbdBytes));

        IParticipantIdentifier receiverPid =
                sbdhData.getReceiverAsIdentifier();

        log.info("Receiver: {}", receiverPid.getURIEncoded());
        log.info("DocType:  {}",
                sbdhData.getDocumentTypeAsIdentifier().getURIEncoded());

        // ── Extract inner business document element ───────────────
        Element businessMsgElement = sbdhData.getBusinessMessage();
        if (businessMsgElement == null) {
            log.warn("No business message in SBD — skipping: {}", filePath);
            return "⏭ SKIPPED — No business message";
        }

        String localName = businessMsgElement.getLocalName();
        boolean isCreditNote = "CreditNote".equals(localName);
        log.info("Document type: {}", localName);

        // ── Pick executor set ─────────────────────────────────────
        String docTypeValue = sbdhData.getDocumentTypeAsIdentifier().getValue();
        boolean isSelfBilling = docTypeValue != null && docTypeValue.contains("selfbilling-1@om-1");

        log.info("isSelfBilling: {}", isSelfBilling);

        IValidationExecutorSet<IValidationSourceXML> executorSet;
        if (isSelfBilling) {
            executorSet = isCreditNote ? SB_CREDIT_NOTE_VES : SB_INVOICE_VES;
        } else {
            executorSet = isCreditNote ? CREDIT_NOTE_VES : INVOICE_VES;
        }

        if (executorSet == null) {
            log.error("Executor set not found for: {}", localName);
            return "❌ ERROR — Schematron VES not found for: " + localName;
        }

        // ── Validate with Schematron ──────────────────────────────
        IValidationSourceXML source = ValidationSourceXML.create(
                filePath,
                businessMsgElement);

        ValidationResultList results =
                ValidationExecutionManager.executeValidation(
                        IValidityDeterminator.createDefault(),
                        executorSet,
                        source);

        int errorCount = 0;
        for (ValidationResult result : results) {
            for (IError error : result.getErrorList()) {
                if (error.getErrorLevel().isGE(EErrorLevel.ERROR)) {
                    errorCount++;
                    log.warn("Schematron ERROR — rule: {}, msg: {}",
                            error.getErrorID(),
                            error.getErrorText(Locale.ENGLISH));
                }
            }
        }

        if (errorCount > 0) {
            log.warn("Document has {} Schematron error(s) — REJECTING, not sending: {}",
                    errorCount, filePath);
            return "❌ REJECTED — " + errorCount + " Schematron error(s), not sent";
        }

        log.info("Schematron PASSED — sending to Testbed");

        // ── SMP truststore ────────────────────────────────────────
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        int i = 0;
        for (X509Certificate cert :
                PeppolTrustedCA.peppolTestSMP()
                        .getAllTrustedAPCertificates().getAllTrustedCACertificates()) {
            trustStore.setCertificateEntry("smp-ca-" + (i++), cert);
        }

        SMPClientReadOnly smpClient = new SMPClientReadOnly(
                PeppolNaptrURLProvider.INSTANCE,
                receiverPid,
                ESML.DIGIT_TEST);
        smpClient.setTrustStore(trustStore);

        // ── Send ──────────────────────────────────────────────────
        EAS4UserMessageSendResult result =
                Phase4PeppolSender.sbdhBuilder()
                        .cryptoFactory(as4CryptoFactory)
                        .payloadAndMetadata(sbdhData)
                        .smpClient(smpClient)
                        .senderPartyID("POM001182")
                        .countryC1("OM")
                        .checkReceiverAPCertificate(true)
                        .signalMsgConsumer(
                                (Ebms3SignalMessage signalMsg,
                                 IAS4IncomingMessageMetadata meta,
                                 IAS4IncomingMessageState state) -> {
                                    if (signalMsg.getError() != null
                                            && !signalMsg.getError().isEmpty()) {
                                        signalMsg.getError().forEach(e ->
                                                log.error("EBMS3 — code: {}, detail: {}",
                                                        e.getErrorCode(),
                                                        e.getErrorDetail()));
                                    } else {
                                        log.info("Receipt OK");
                                    }
                                })
                        .sendMessageAndCheckForReceipt();

        log.info("Testbed send result: {}", result);

        return result.isSuccess()
                ? "✅ SUCCESS — " + result
                : "❌ FAILED — " + result;
    }
}