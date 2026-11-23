package com.baramej.fawtara.peppol;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.pipeline.PermanentFailureException;
import com.baramej.fawtara.pipeline.TransientFailureException;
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

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Sends ONE signed PINT-OM invoice / credit note to the buyer's AP (C3) over AS4.
 * Receiver AP is resolved via SML/SMP (NAPTR). No status handling here.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PeppolInvoiceSender {

    private final IAS4CryptoFactory as4CryptoFactory;
    private final PeppolNetwork network;
    private final com.baramej.fawtara.config.PeppolProperties props;

    private static final PeppolIdentifierFactory IDF = PeppolIdentifierFactory.INSTANCE;
    private static final String OMAN_SCHEME    = "0248";
    private static final String DOCTYPE_SCHEME = "peppol-doctype-wildcard";
    private static final String PROCESS_SCHEME = "cenbii-procid-ubl";

    @Value("${fawtara.peppol.use-testbed:false}")             private boolean useTestbed;
    @Value("${fawtara.peppol.testbed-receiver-scheme:9922}")  private String testbedReceiverScheme;
    @Value("${fawtara.peppol.testbed-receiver-value:OPTBCNTRLP1007}") private String testbedReceiverValue;
    @Value("${fawtara.peppol.ap-seat-id}")                    private String apSeatId;
    @Value("${fawtara.peppol.mls-value}")                     private String mlsValue;

    public record Result(String senderId, String receiverId, String documentTypeId, String processId) {}

    public Result send(Invoice invoice, String signedXml, String transmissionId) {
        try {
            org.apache.xml.security.Init.init();

            IParticipantIdentifier senderPid = IDF.createParticipantIdentifierWithDefaultScheme(
                    OMAN_SCHEME + ":" + invoice.getSellerVatin());

            String routed = invoice.getReceiverParticipantId() != null
                    ? invoice.getReceiverParticipantId()
                    : OMAN_SCHEME + ":" + invoice.getBuyerVatin();
            IParticipantIdentifier receiverPid = useTestbed
                    ? IDF.createParticipantIdentifierWithDefaultScheme(testbedReceiverScheme + ":" + testbedReceiverValue)
                    : IDF.createParticipantIdentifierWithDefaultScheme(routed);

            String typeCode       = invoice.getInvoiceTypeCode();
            boolean isCreditNote  = "381".equals(typeCode) || "261".equals(typeCode);
            boolean isSelfBilling = "389".equals(typeCode) || "261".equals(typeCode);

            String customization = isSelfBilling ? "selfbilling-1@om-1" : "billing-1@om-1";
            String processId     = isSelfBilling ? "urn:peppol:bis:selfbilling" : "urn:peppol:bis:billing";
            String rootNs = isCreditNote
                    ? "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2"
                    : "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
            String docTypeId = rootNs + "::" + (isCreditNote ? "CreditNote" : "Invoice")
                    + "##urn:peppol:pint:" + customization + "::2.1";

            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            Document doc = dbf.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(signedXml.getBytes(StandardCharsets.UTF_8)));

            PeppolSBDHData sbdh = new PeppolSBDHData(IDF);
            sbdh.setSender(senderPid.getScheme(), senderPid.getValue());
            sbdh.setReceiver(receiverPid.getScheme(), receiverPid.getValue());
            sbdh.setDocumentType(IDF.createDocumentTypeIdentifier(DOCTYPE_SCHEME, docTypeId));
            sbdh.setProcess(PROCESS_SCHEME, processId);
            sbdh.setStandard(rootNs);
            sbdh.setTypeVersion("2.1");
            sbdh.setType(isCreditNote ? "CreditNote" : "Invoice");
            sbdh.setInstanceIdentifier(transmissionId);          // fresh UUIDv4 per transmission
            sbdh.setCountryC1("OM");
            sbdh.setMLSType(EPeppolMLSType.ALWAYS_SEND);
            sbdh.setMLSToScheme("0242");
            sbdh.setMLSToValue("0242:" + mlsValue);
            sbdh.setCreationDateAndTime(XMLOffsetDateTime.of(OffsetDateTime.now()));
            sbdh.setBusinessMessageNoClone(doc.getDocumentElement());

            SMPClientReadOnly smpClient = network.smpClient(receiverPid);

            List<String> signalErrors = new ArrayList<>();

            log.info("AS4 send — invoice {}, transmission {}, {} → {}",
                    invoice.getInvoiceUuid(), transmissionId,
                    senderPid.getURIEncoded(), receiverPid.getURIEncoded());

            EAS4UserMessageSendResult result = Phase4PeppolSender.sbdhBuilder()
                    .cryptoFactory(as4CryptoFactory)
                    .payloadAndMetadata(sbdh)
                    .receiverParticipantID(receiverPid)
                    .smpClient(smpClient)
                    .senderPartyID(apSeatId)
                    .countryC1("OM")
                    .checkReceiverAPCertificate(props.isCheckReceiverApCertificate())// re-enabled in P0 hardening
                    .signalMsgConsumer((Ebms3SignalMessage sig,
                                        IAS4IncomingMessageMetadata meta,
                                        IAS4IncomingMessageState state) -> {
                        if (sig.getError() != null) {
                            sig.getError().forEach(e ->
                                    signalErrors.add(e.getErrorCode() + ": " + e.getErrorDetail()));
                        }
                    })
                    .sendMessageAndCheckForReceipt();

            if (!result.isSuccess()) {
                String detail = "AS4 result " + result.name()
                        + (signalErrors.isEmpty() ? "" : " — " + String.join("; ", signalErrors));
                String r = result.name();
                if (r.contains("TRANSPORT") || r.contains("NO_SIGNAL")) {
                    throw new TransientFailureException(detail);
                }
                throw new PermanentFailureException(detail);
            }

            log.info("AS4 receipt OK — invoice {}, transmission {}", invoice.getInvoiceUuid(), transmissionId);
            return new Result(senderPid.getURIEncoded(), receiverPid.getURIEncoded(),
                    DOCTYPE_SCHEME + "::" + docTypeId, processId);

        } catch (PermanentFailureException | TransientFailureException e) {
            throw e;
        } catch (Exception e) {
            // SMP/DNS lookup, TLS, IO … — treat as transient (routing pre-check comes in Phase 2)
            throw new TransientFailureException("AS4 send error: " + e.getMessage(), e);
        }
    }


}