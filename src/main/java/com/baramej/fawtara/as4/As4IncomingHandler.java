package com.baramej.fawtara.as4;

import com.helger.http.header.HttpHeaderMap;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.phase4.crypto.IAS4CryptoFactory;
import com.helger.phase4.ebms3header.Ebms3PartyId;
import com.helger.phase4.ebms3header.Ebms3UserMessage;
import com.helger.phase4.error.AS4ErrorList;
import com.helger.phase4.incoming.IAS4IncomingMessageMetadata;
import com.helger.phase4.incoming.IAS4IncomingMessageState;
import com.helger.phase4.peppol.Phase4PeppolSender;
import com.helger.phase4.peppol.servlet.IPhase4PeppolIncomingSBDHandlerSPI;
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
import com.baramej.fawtara.tdd.ReceivedInvoiceExtractor;
import com.baramej.fawtara.tdd.TddBuilderService;
import com.baramej.fawtara.tdd.TddSubmissionService;
import lombok.extern.slf4j.Slf4j;
import org.unece.cefact.namespaces.sbdh.StandardBusinessDocument;
import org.unece.cefact.namespaces.sbdh.Scope;
import org.w3c.dom.Element;

import javax.annotation.Nonnull;
import java.io.ByteArrayInputStream;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
public class As4IncomingHandler implements IPhase4PeppolIncomingSBDHandlerSPI {

    private static final PeppolIdentifierFactory IDF = PeppolIdentifierFactory.INSTANCE;

    private static final IValidationExecutorSet<IValidationSourceXML> INVOICE_VES;
    private static final IValidationExecutorSet<IValidationSourceXML> CREDIT_NOTE_VES;
    private static final IValidationExecutorSet<IValidationSourceXML> SB_INVOICE_VES;
    private static final IValidationExecutorSet<IValidationSourceXML> SB_CREDIT_NOTE_VES;

    static {
        ValidationExecutorSetRegistry<IValidationSourceXML> registry = new ValidationExecutorSetRegistry<>();
        PeppolValidationPintOM.init(registry);
        INVOICE_VES        = registry.getOfID(PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_INVOICE_1_0_1);
        CREDIT_NOTE_VES     = registry.getOfID(PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_CREDIT_NOTE_1_0_1);
        SB_INVOICE_VES      = registry.getOfID(PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_SB_INVOICE_1_0_1);
        SB_CREDIT_NOTE_VES  = registry.getOfID(PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_SB_CREDIT_NOTE_1_0_1);
    }

    /**
     * Holds the resolved MLS destination extracted from SBDH MLS_TO scope.
     * scheme = e.g. "iso6523-actorid-upis"
     * spid   = e.g. "000005-TESTBED.3001"  (the EndpointID value for ReceiverParty)
     * participantId = e.g. "0242:000005-TESTBED.3001" (scheme:value for receiverParticipantID)
     */
    private record MlsDestination(String scheme, String spid, String participantId,
                                  String schemeCode, IParticipantIdentifier pid) {}

    /**
     * A single validation error to report in the MLS.
     * ruleId           — Schematron rule ID, or "UNKNOWN" for raw XSD/SAX errors
     * message          — human-readable violation text
     * statusReasonCode — "SV" (Syntax Violation, from XSD schema check) or
     *                     "BV" (Business rule Violation, from Schematron)
     */

    @Override
    public void handleIncomingSBD(
            @Nonnull IAS4IncomingMessageMetadata aMessageMetadata,
            @Nonnull HttpHeaderMap aHeaders,
            @Nonnull Ebms3UserMessage aUserMessage,
            @Nonnull byte[] aSBDBytes,
            @Nonnull StandardBusinessDocument aSBD,
            @Nonnull PeppolSBDHData aPeppolSBD,
            @Nonnull IAS4IncomingMessageState aIncomingState,
            @Nonnull AS4ErrorList aProcessingErrorMessages) throws Exception {

        String senderId   = aPeppolSBD.getSenderScheme()   + "::" + aPeppolSBD.getSenderValue();
        String receiverId = aPeppolSBD.getReceiverScheme() + "::" + aPeppolSBD.getReceiverValue();
        String docTypeId  = aPeppolSBD.getDocumentTypeScheme() + "::" + aPeppolSBD.getDocumentTypeValue();
        String messageId  = aUserMessage.getMessageInfo().getMessageId();
        String instanceId = aPeppolSBD.getInstanceIdentifier();

        log.info("AS4 invoice received — messageId: {}, from: {}, to: {}, docType: {}",
                messageId, senderId, receiverId, docTypeId);
        log.info("SBD size: {} bytes", aSBDBytes.length);

        // ── Extract sender AP signing certificate and CN ──────────────────────
        X509Certificate senderApCert = null;
        String senderApCn = null;
        try {
            senderApCert = (X509Certificate) aIncomingState.getSigningCertificate();
            if (senderApCert != null) {
                String dn = senderApCert.getSubjectX500Principal().getName();
                log.info("Sender AP cert DN: {}", dn);
                for (String part : dn.split(",")) {
                    part = part.trim();
                    if (part.startsWith("CN=")) {
                        senderApCn = part.substring(3).trim();
                        break;
                    }
                }
            } else {
                log.warn("Signing certificate is null in incoming state");
            }
        } catch (Exception e) {
            log.warn("Could not extract signer cert from incoming state", e);
        }

        log.info("Sender AP cert CN: {}, cert present: {}", senderApCn, senderApCert != null);

        if (senderApCn == null) {
            senderApCn = "POP000005";
            log.warn("Could not determine sender AP CN from cert DN — falling back to '{}'", senderApCn);
        }

        // ── Incoming MLS (ApplicationResponse) for OUR invoice / TDD transmissions ──
        if (docTypeId.contains("ApplicationResponse")) {
            try {
                SpringContextHolder.getBean(com.baramej.fawtara.pipeline.MlsService.class)
                        .onMlsReceived(aPeppolSBD.getBusinessMessage(), instanceId, senderApCn, senderId);
            } catch (Exception e) {
                log.error("MLS processing failed — messageId: {}, instance: {}", messageId, instanceId, e);
            }
            return;   // AS4 receipt is still returned by phase4
        }

        // ── Resolve MLS destination from SBDH MLS_TO scope ───────────────────
        // Per the Peppol MLS spec, the SBDH may carry an MLS_TO BusinessScope element
        // that overrides the default C2 address for sending the MLS response.
        // Format: type="MLS_TO", identifier="<scheme>", instanceIdentifier="<schemeCode>:<spid>"
        // Example: identifier="iso6523-actorid-upis", instanceIdentifier="0242:000005-TESTBED.3001"
        // When present this MUST be used as the MLS receiver — the AS4 From/PartyId only
        // carries the bare Seat ID (e.g. "POP000005") and is NOT sufficient.
        MlsDestination mlsDest = resolveMlsDestination(aSBD, aPeppolSBD, senderApCn);
        log.info("Resolved MLS destination — participantId: {}, spid (EndpointID): {}, toPartyID: {}",
                mlsDest.participantId(), mlsDest.spid(), senderApCn);

        // ── Invoice / Credit Note for one of our clients → store first, process async ──
        boolean isBusinessDoc = docTypeId.contains("Invoice") || docTypeId.contains("CreditNote");
        if (!isBusinessDoc) {
            log.info("Unsupported document type {} — receipt only, messageId: {}", docTypeId, messageId);
            return;
        }
        Element businessDoc = aPeppolSBD.getBusinessMessage();
        if (businessDoc == null) {
            throw new IllegalStateException("No business message in SBD — messageId " + messageId);
        }

        // Throws on DB/MinIO failure → phase4 returns an AS4 error → sender retries (nothing lost)
        String receivedUuid = SpringContextHolder.getBean(com.baramej.fawtara.inbound.InboundService.class)
                .receive(new com.baramej.fawtara.inbound.InboundService.Incoming(
                        messageId, instanceId, senderId, receiverId,
                        aPeppolSBD.getReceiverScheme(), aPeppolSBD.getReceiverValue(),
                        docTypeId, senderApCn, senderApCert,
                        mlsDest.scheme(), mlsDest.participantId(), mlsDest.spid(),
                        aSBDBytes, businessDoc));

        log.info("AS4 document accepted — messageId: {}, receivedUuid: {}. MLS follows after validation & delivery.",
                messageId, receivedUuid);
    }

    /**
     * Resolves where to send the MLS response.
     *
     * Priority order per the Peppol MLS spec:
     *   1. SBDH BusinessScope element with type="MLS_TO"
     *      → instanceIdentifier contains "<schemeCode>:<spid>", e.g. "0242:000005-TESTBED.3001"
     *      → identifier contains the participant scheme, e.g. "iso6523-actorid-upis"
     *   2. Fall back: derive from SBDH sender (aPeppolSBD sender scheme/value) + cert CN SPID
     */



    private MlsDestination resolveMlsDestination(StandardBusinessDocument aSBD,
                                                 PeppolSBDHData aPeppolSBD,
                                                 String senderApCn) {
        // 1. Check for MLS_TO scope in SBDH
        try {
            if (aSBD.getStandardBusinessDocumentHeader() != null
                    && aSBD.getStandardBusinessDocumentHeader().getBusinessScope() != null) {
                List<Scope> scopes = aSBD.getStandardBusinessDocumentHeader().getBusinessScope().getScope();
                if (scopes != null) {
                    for (Scope scope : scopes) {
                        if ("MLS_TO".equals(scope.getType())) {
                            String instanceId = scope.getInstanceIdentifier(); // e.g. "0242:000005-TESTBED.3001"
                            String scheme     = scope.getIdentifier();          // e.g. "iso6523-actorid-upis"
                            log.info("Found SBDH MLS_TO scope — scheme: {}, instanceIdentifier: {}", scheme, instanceId);

                            if (instanceId != null && instanceId.contains(":")) {
                                int colon      = instanceId.indexOf(':');
                                String schemeCode = instanceId.substring(0, colon);   // "0242"
                                String spid       = instanceId.substring(colon + 1);  // "000005-TESTBED.3001"

                                IParticipantIdentifier pid = IDF.createParticipantIdentifier(scheme, instanceId);
                                if (pid != null) {
                                    log.info("MLS_TO resolved — schemeCode: {}, spid: {}, pid: {}", schemeCode, spid, pid.getURIEncoded());
                                    return new MlsDestination(scheme, spid, instanceId, schemeCode, pid);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Error reading MLS_TO from SBDH scopes", e);
        }

        // 2. Fall back: use SBDH sender as MLS receiver, bare 6-digit SPID from cert CN
        log.warn("No MLS_TO scope found in SBDH — falling back to SBDH sender as MLS receiver");
        String fallbackScheme     = aPeppolSBD.getSenderScheme();
        String fallbackValue      = aPeppolSBD.getSenderValue();
        String fallbackSpid       = extractSpisFromApCn(senderApCn);
        String fallbackSchemeCode = "0242";
        IParticipantIdentifier fallbackPid = IDF.createParticipantIdentifier(fallbackScheme, fallbackValue);
        return new MlsDestination(fallbackScheme, fallbackSpid,
                fallbackSchemeCode + ":" + fallbackSpid, fallbackSchemeCode, fallbackPid);
    }



    /** Extracts the 6-digit Main ID from a Peppol Seat ID / cert CN, e.g. "POM001182" → "001182". */
    private String extractSpisFromApCn(String apCn) {
        if (apCn == null) return "000000";
        Matcher m = Pattern.compile("[0-9]{6}").matcher(apCn);
        if (m.find()) return m.group();
        log.warn("Could not extract 6-digit SP-IS from AP CN '{}' — using as-is", apCn);
        return apCn;
    }

    /**
     * Builds a valid MLS ApplicationResponse XML (SCH-MLS-01 through SCH-MLS-31).
     * Each error carries its own StatusReasonCode ("SV" for XSD/syntax errors,
     * "BV" for Schematron/business rule errors) instead of a single hardcoded value.
     */




    @Override
    public void processAS4ResponseMessage(
            @Nonnull IAS4IncomingMessageMetadata aMessageMetadata,
            @Nonnull IAS4IncomingMessageState aIncomingState,
            @Nonnull String sResponseMessageID,
            byte[] aResponseBytes,
            boolean bResponsePayloadIsAvailable,
            @Nonnull AS4ErrorList aErrorList) {
        log.info("AS4 response sent — responseMessageId: {}, payloadAvailable: {}, errors: {}",
                sResponseMessageID, bResponsePayloadIsAvailable, aErrorList.size());
    }
}