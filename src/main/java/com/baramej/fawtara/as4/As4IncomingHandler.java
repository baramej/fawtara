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
    private record MlsError(String ruleId, String message, String statusReasonCode) {}
    private static final java.util.concurrent.ExecutorService TDD_EXECUTOR =
            java.util.concurrent.Executors.newFixedThreadPool(2);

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

        // ── Only validate Invoice / CreditNote documents ──────────────────────
        boolean isInvoice    = docTypeId.contains("Invoice");
        boolean isCreditNote = docTypeId.contains("CreditNote");
        boolean isSelfBilling = docTypeId.contains("selfbilling-1@om-1");

        if (!isInvoice && !isCreditNote) {
            log.info("Non-invoice document received — messageId: {}. Receipt sent automatically.", messageId);
            return;
        }

        // ── Extract business document element from SBDH ───────────────────────
        Element businessDoc = aPeppolSBD.getBusinessMessage();
        if (businessDoc == null) {
            log.warn("No business message found in SBD — messageId: {}", messageId);
            return;
        }

        // ── Schematron validation ─────────────────────────────────────────────
        IValidationExecutorSet<IValidationSourceXML> ves;
        if (isSelfBilling) {
            ves = isCreditNote ? SB_CREDIT_NOTE_VES : SB_INVOICE_VES;
        } else {
            ves = isCreditNote ? CREDIT_NOTE_VES : INVOICE_VES;
        }
        log.info("Selected VES for docType '{}' — isSelfBilling: {}, isCreditNote: {}",
                docTypeId, isSelfBilling, isCreditNote);
        List<MlsError> errors = new ArrayList<>();

        if (ves != null) {
            IValidationSourceXML source = ValidationSourceXML.create(messageId, businessDoc);
            ValidationResultList results = ValidationExecutionManager.executeValidation(
                    IValidityDeterminator.createDefault(), ves, source);

            log.info("Validation executed for docType '{}' — VES returned {} result set(s)",
                    docTypeId, results.size());

            // resultIndex distinguishes WHICH executor produced each error.
            // Index 0 is the XSD schema check (syntax) — errors here have no
            // Schematron rule ID and are reported as StatusReasonCode "SV".
            // Index 1+ are Schematron artifacts (business rules) — reported as "BV".
            int resultIndex = 0;
            for (ValidationResult result : results) {

                int errorCountInResult = 0;
                for (com.helger.diagnostics.error.IError error : result.getErrorList()) {
                    if (error.getErrorLevel().isGE(com.helger.diagnostics.error.level.EErrorLevel.ERROR)) {
                        errorCountInResult++;
                    }
                }
                log.info("Result[{}] — errors(>=ERROR): {}", resultIndex, errorCountInResult);

                for (com.helger.diagnostics.error.IError error : result.getErrorList()) {
                    if (error.getErrorLevel().isGE(com.helger.diagnostics.error.level.EErrorLevel.ERROR)) {
                        String ruleId = error.getErrorID() != null ? error.getErrorID() : "UNKNOWN";
                        String msg    = error.getErrorText(Locale.ENGLISH);

                        String location   = "NO_LOCATION";
                        String resourceId = null;
                        String field      = null;
                        int line = -1;
                        int col  = -1;
                        if (error.getErrorLocation() != null) {
                            location   = error.getErrorLocation().getAsString();
                            resourceId = error.getErrorLocation().getResourceID();
                            line       = error.getErrorLocation().getLineNumber();
                            col        = error.getErrorLocation().getColumnNumber();
                        }

                        // ── Classify: XSD/syntax error vs Schematron/business rule error ──
                        // Two independent signals, both must agree with "it's the schema
                        // stage" for SV — resultIndex 0 is the schema executor in this VES,
                        // and raw XSD/SAX errors never carry a real Schematron rule ID.
                        boolean isSyntaxError = (resultIndex == 0)
                                || "UNKNOWN".equals(ruleId)
                                || msg.startsWith("[SAX]");
                        String statusReasonCode = isSyntaxError ? "SV" : "BV";

                        log.warn("Schematron ERROR — result[{}], rule: {}, location: {}, resourceId: {}, field: {}, line: {}, col: {}, statusReasonCode: {}, msg: {}",
                                resultIndex, ruleId, location, resourceId, field, line, col, statusReasonCode, msg);

                        errors.add(new MlsError(ruleId, msg, statusReasonCode));
                    }
                }
                resultIndex++;
            }

            // ── Diagnostic only — does NOT change what gets sent in the MLS.
            // Shows exact-duplicate (ruleId + message) pairs so you can see how much
            // of the total count is repeated identical violations. ──────────────────
            Map<String, Integer> dupCounts = new LinkedHashMap<>();
            for (MlsError e : errors) {
                String key = e.ruleId() + " :: " + e.message();
                dupCounts.merge(key, 1, Integer::sum);
            }
            for (Map.Entry<String, Integer> entry : dupCounts.entrySet()) {
                if (entry.getValue() > 1) {
                    log.warn("DUPLICATE VIOLATION — occurs {} times across result sets: {}",
                            entry.getValue(), entry.getKey());
                }
            }

            long svCount = errors.stream().filter(e -> "SV".equals(e.statusReasonCode())).count();
            long bvCount = errors.stream().filter(e -> "BV".equals(e.statusReasonCode())).count();
            log.info("Distinct (ruleId+message) violations: {}, total raw error lines: {} (SV: {}, BV: {})",
                    dupCounts.size(), errors.size(), svCount, bvCount);

        } else {
            log.warn("No validation executor set found for docType: {}", docTypeId);
        }

        log.info("Schematron validation summary — total errors: {}", errors.size());


        if (errors.isEmpty()) {
            log.info("Received document VALID — messageId: {}. Sending positive MLS (AB).", messageId);
            sendMls(aPeppolSBD, instanceId, true, null, senderApCn, senderApCert, mlsDest);

            final Element businessDocFinal = businessDoc;
            final boolean isCreditNoteFinal = isCreditNote;
            final boolean isSelfBillingFinal = isSelfBilling;
            final String messageIdFinal = messageId;
            TDD_EXECUTOR.submit(() ->
                    submitTddForReceivedInvoice(businessDocFinal, aSBDBytes, isCreditNoteFinal, isSelfBillingFinal, messageIdFinal));

        } else {
            log.warn("Received document INVALID — {} error(s). Sending negative MLS (RE).", errors.size());
            sendMls(aPeppolSBD, instanceId, false, errors, senderApCn, senderApCert, mlsDest);
        }

        log.info("AS4 message processed — messageId: {}. Receipt sent automatically by phase4.", messageId);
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

    private void submitTddForReceivedInvoice(Element invoiceRoot, byte[] aSBDBytes,
                                             boolean isCreditNote, boolean isSelfBilling, String messageId) {
        try {
            ReceivedInvoiceExtractor extractor = SpringContextHolder.getBean(ReceivedInvoiceExtractor.class);
            TddBuilderService tddBuilder = SpringContextHolder.getBean(TddBuilderService.class);
            TddSubmissionService tddSubmission = SpringContextHolder.getBean(TddSubmissionService.class);

            com.baramej.fawtara.entity.Invoice invoice = extractor.extractForTdd(invoiceRoot);
            String typeCode;
            if (isCreditNote) {
                typeCode = isSelfBilling ? "261" : "381";
            } else {
                typeCode = isSelfBilling ? "389" : invoice.getInvoiceTypeCode(); // 389 = Self-Billing Invoice
            }
            invoice.setInvoiceTypeCode(typeCode);

            javax.xml.transform.TransformerFactory tf = javax.xml.transform.TransformerFactory.newInstance();
            java.io.StringWriter sw = new java.io.StringWriter();
            tf.newTransformer().transform(
                    new javax.xml.transform.dom.DOMSource(invoiceRoot),
                    new javax.xml.transform.stream.StreamResult(sw));
            String invoiceXml = sw.toString();

            TddBuilderService.TddResult tddResult = tddBuilder.buildTdd(
                    invoice,
                    invoice.getInvoiceUuidV5(),
                    invoiceXml,
                    SpringContextHolder.getBean(com.baramej.fawtara.config.PeppolProperties.class).getTaxAuthorityId(),
                    TddBuilderService.REPORTER_ROLE_RECEIVER,
                    isSelfBilling);

            boolean sent = tddSubmission.sendTddToTaxAuthority(tddResult.tddXml(), tddResult.tddUuid());
            log.info("TDD submission for received invoice — messageId: {}, tddUuid: {}, success: {}",
                    messageId, tddResult.tddUuid(), sent);
        } catch (Exception e) {
            log.error("Failed to build/submit TDD for received invoice — messageId: {}", messageId, e);
        }
    }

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

    private void sendMls(PeppolSBDHData aPeppolSBD,
                         String instanceId,
                         boolean accepted,
                         List<MlsError> errors,
                         String toPartyId,
                         X509Certificate senderApCert,
                         MlsDestination mlsDest) {
        try {
            String ourScheme = aPeppolSBD.getReceiverScheme();
            String ourValue  = aPeppolSBD.getReceiverValue().toUpperCase();

            log.info("MLS sender (us): {}:{}", ourScheme, ourValue);
            log.info("MLS receiver (MLS_TO): participantId={}, spid={}", mlsDest.participantId(), mlsDest.spid());
            log.info("toPartyID (AS4 envelope): {}, cert present: {}", toPartyId, senderApCert != null);

            IParticipantIdentifier senderPid   = IDF.createParticipantIdentifier(ourScheme, ourValue);
            // receiverPid comes from MLS_TO — this is what determines the SBDH sender/receiver
            // of the MLS message, NOT the original SBDH sender.
            IParticipantIdentifier receiverPid = mlsDest.pid();

            if (senderPid == null || receiverPid == null) {
                log.error("Failed to create participant identifiers — senderPid: {}, receiverPid: {}",
                        senderPid, receiverPid);
                return;
            }

            // ── Derive our own AP CN (fromPartyID) from our keystore cert ─────
            IAS4CryptoFactory cryptoFactory = SpringContextHolder.getBean(IAS4CryptoFactory.class);
            String ourApCn = "POM001182";
            try {
                java.security.KeyStore ks = cryptoFactory.getKeyStore();
                if (ks != null) {
                    String alias = cryptoFactory.getKeyAlias();
                    X509Certificate ourCert = (X509Certificate) ks.getCertificate(alias);
                    if (ourCert != null) {
                        String dn = ourCert.getSubjectX500Principal().getName();
                        for (String part : dn.split(",")) {
                            part = part.trim();
                            if (part.startsWith("CN=")) {
                                ourApCn = part.substring(3).trim();
                                break;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Could not extract own AP CN from keystore — using fallback '{}'", ourApCn, e);
            }
            log.info("Our AP CN (fromPartyID / senderPartyID): {}", ourApCn);

            // ourSpis: 6-digit Main ID from our cert CN  e.g. "001182"
            // theirSpis: full SPID from MLS_TO           e.g. "000005-TESTBED.3001"
            String ourSpis   = extractSpisFromApCn(ourApCn);
            String theirSpis = mlsDest.spid();
            log.info("MLS XML EndpointIDs — SenderParty (us): {}, ReceiverParty (them): {}", ourSpis, theirSpis);

            String responseCode = accepted ? "AB" : "RE";

            String mlsXml = buildMlsXml(
                    instanceId,
                    ourSpis,          // SenderParty/EndpointID   schemeID="0242"
                    theirSpis,        // ReceiverParty/EndpointID schemeID="0242"
                    "0242",
                    "0242",
                    responseCode,
                    errors
            );

            log.debug("Built MLS XML:\n{}", mlsXml);

            byte[] mlsBytes = mlsXml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            com.baramej.fawtara.config.PeppolProperties peppolProps =
                    SpringContextHolder.getBean(com.baramej.fawtara.config.PeppolProperties.class);
            String override = peppolProps.getMlsEndpointOverride();
            boolean useOverride = override != null && !override.isBlank();

            javax.xml.parsers.DocumentBuilderFactory dbf =
                    javax.xml.parsers.DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            org.w3c.dom.Element mlsElement = dbf.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(mlsBytes))
                    .getDocumentElement();

            log.info("Sending MLS ({}) — fromPartyID: {}, toPartyID: {}, endpoint: {}",
                    responseCode, ourApCn, toPartyId, useOverride ? override : "SMP lookup");

            var mlsBuilder = Phase4PeppolSender.builder()
                    .cryptoFactory(cryptoFactory)
                    .senderParticipantID(senderPid)
                    .receiverParticipantID(receiverPid)   // ← MLS_TO participant ID
                    .documentTypeID(IDF.createDocumentTypeIdentifier(
                            "busdox-docid-qns",
                            "urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2" +
                                    "::ApplicationResponse##urn:peppol:edec:mls:1.0::2.1"))
                    .processID(IDF.createProcessIdentifier(
                            "cenbii-procid-ubl",
                            "urn:peppol:edec:mls"))
                    .senderPartyID(ourApCn)
                    .fromPartyIDType("urn:fdc:peppol.eu:2017:identifiers:ap")
                    .toPartyIDType("urn:fdc:peppol.eu:2017:identifiers:ap")
                    .toPartyID(toPartyId)
                    .sbdhType("ApplicationResponse")
                    .sbdhTypeVersion("2.1")
                    .sbdhStandard("urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2")
                    .sbdhInstanceIdentifier(UUID.randomUUID().toString())
                    .countryC1("OM")
                    .payload(mlsElement)
                    .checkReceiverAPCertificate(peppolProps.isCheckReceiverApCertificate());

            if (useOverride) {
                mlsBuilder.receiverEndpointDetails(senderApCert, override);
            } else {
                mlsBuilder.smpClient(SpringContextHolder
                        .getBean(com.baramej.fawtara.peppol.PeppolNetwork.class)
                        .smpClient(receiverPid));
            }

            EAS4UserMessageSendResult result = mlsBuilder.sendMessageAndCheckForReceipt();

            log.info("MLS transmission result: {}", result);

        } catch (Exception e) {
            log.error("Failed to send MLS response", e);
        }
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
    private String buildMlsXml(String instanceId,
                               String senderEndpointId,
                               String receiverEndpointId,
                               String senderSchemeId,
                               String receiverSchemeId,
                               String responseCode,
                               List<MlsError> errors) {
        OffsetDateTime now = OffsetDateTime.now();
        String issueDate = now.toLocalDate().toString();
        String issueTime = String.format("%02d:%02d:%02dZ", now.getHour(), now.getMinute(), now.getSecond());

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<ubl:ApplicationResponse\n");
        sb.append("  xmlns:ubl=\"urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2\"\n");
        sb.append("  xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\"\n");
        sb.append("  xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\">\n");
        sb.append("  <cbc:CustomizationID>urn:peppol:edec:mls:1.0</cbc:CustomizationID>\n");
        sb.append("  <cbc:ProfileID>urn:peppol:edec:mls</cbc:ProfileID>\n");
        sb.append("  <cbc:ID>").append(UUID.randomUUID()).append("</cbc:ID>\n");
        sb.append("  <cbc:IssueDate>").append(issueDate).append("</cbc:IssueDate>\n");
        sb.append("  <cbc:IssueTime>").append(issueTime).append("</cbc:IssueTime>\n");

        sb.append("  <cac:SenderParty>\n");
        sb.append("    <cbc:EndpointID schemeID=\"").append(escapeXml(senderSchemeId)).append("\">")
                .append(escapeXml(senderEndpointId)).append("</cbc:EndpointID>\n");
        sb.append("  </cac:SenderParty>\n");

        sb.append("  <cac:ReceiverParty>\n");
        sb.append("    <cbc:EndpointID schemeID=\"").append(escapeXml(receiverSchemeId)).append("\">")
                .append(escapeXml(receiverEndpointId)).append("</cbc:EndpointID>\n");
        sb.append("  </cac:ReceiverParty>\n");

        sb.append("  <cac:DocumentResponse>\n");
        sb.append("    <cac:Response>\n");
        sb.append("      <cbc:ResponseCode>").append(responseCode).append("</cbc:ResponseCode>\n");
        if ("RE".equals(responseCode)) {
            sb.append("      <cbc:Description>Rejected due to validation errors</cbc:Description>\n");
        }
        sb.append("    </cac:Response>\n");

        sb.append("    <cac:DocumentReference>\n");
        sb.append("      <cbc:ID>").append(escapeXml(instanceId)).append("</cbc:ID>\n");
        sb.append("    </cac:DocumentReference>\n");

        if ("RE".equals(responseCode) && errors != null && !errors.isEmpty()) {
            for (MlsError error : errors) {
                sb.append("    <cac:LineResponse>\n");
                sb.append("      <cac:LineReference>\n");
                sb.append("        <cbc:LineID>NA</cbc:LineID>\n");
                sb.append("      </cac:LineReference>\n");
                sb.append("      <cac:Response>\n");
                sb.append("        <cbc:Description>[").append(escapeXml(error.ruleId())).append("] ")
                        .append(escapeXml(error.message())).append("</cbc:Description>\n");
                sb.append("        <cac:Status>\n");
                sb.append("          <cbc:StatusReasonCode>").append(escapeXml(error.statusReasonCode()))
                        .append("</cbc:StatusReasonCode>\n");
                sb.append("        </cac:Status>\n");
                sb.append("      </cac:Response>\n");
                sb.append("    </cac:LineResponse>\n");
            }
        }

        sb.append("  </cac:DocumentResponse>\n");
        sb.append("</ubl:ApplicationResponse>\n");
        return sb.toString();
    }

    private String escapeXml(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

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