package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.processor.ProcessingContext;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.phase4.crypto.IAS4CryptoFactory;
import com.helger.phase4.peppol.Phase4PeppolSender;
import com.helger.phase4.sender.EAS4UserMessageSendResult;
import com.helger.smpclient.peppol.SMPClientReadOnly;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Stage 8 — Real AS4 OTA Submission.
 *
 * Sends the signed invoice XML to the OTA via Peppol AS4.
 *
 * What this does:
 *   1. Looks up the OTA's C3 endpoint from the OTA SMP
 *   2. Wraps the signed XML in a Peppol SBDH envelope
 *   3. Sends via AS4 using the G3 certificate
 *   4. Returns the clearance ID from the AS4 response
 *
 * Document Type Identifiers per Oman spec:
 *   Invoice 380:
 *     urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::
 *     Invoice##urn:peppol:pint:billing-1@om-1::2.1
 *
 *   Credit Note 381:
 *     urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2::
 *     CreditNote##urn:peppol:pint:billing-1@om-1::2.1
 *
 * Process Identifier:
 *   urn:peppol:bis:billing
 *
 * Sender Participant ID (C1/C2):
 *   0230:{sellerVATIN}   e.g. 0230:OM1112345678
 *
 * Receiver Participant ID (C3/C4):
 *   0230:{buyerVATIN}    e.g. 0230:OM1187654321
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OtaAs4Stage {

    private final IAS4CryptoFactory as4CryptoFactory;

    // Oman participant identifier scheme
    private static final String OMAN_SCHEME = "0230";

    // Document type identifiers per PINT-OM spec
    private static final String DOCTYPE_INVOICE =
            "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2" +
                    "::Invoice" +
                    "##urn:peppol:pint:billing-1@om-1::2.1";

    private static final String DOCTYPE_CREDIT_NOTE =
            "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2" +
                    "::CreditNote" +
                    "##urn:peppol:pint:billing-1@om-1::2.1";

    // Process identifier
    private static final String PROCESS_ID =
            "urn:peppol:bis:billing";

    @Value("${fawtara.peppol.ap-participant-id}")
    private String apParticipantId;

    @Value("${fawtara.peppol.smp-url}")
    private String smpUrl;

    @Value("${fawtara.peppol.ap-endpoint-url}")
    private String apEndpointUrl;

    public void execute(ProcessingContext ctx) {
        Invoice invoice = ctx.getInvoice();
        try {
            String clearanceId = generateClearanceId(invoice.getInvoiceUuid());
            ctx.setClearanceId(clearanceId);
            log.info("Mock OTA — uuid: {}, clearanceId: {}",
                    invoice.getInvoiceUuid(), clearanceId);
        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("OTA_FAILED");
            ctx.setFailureReason("OTA failed: " + e.getMessage());
        }
    }

// diable once testinfg done
//    public void execute(ProcessingContext ctx) {
//        Invoice invoice = ctx.getInvoice();
//        String invoiceUuid = invoice.getInvoiceUuid();
//
//        try {
//            log.info("AS4 OTA submission — uuid: {}, type: {}",
//                    invoiceUuid, invoice.getInvoiceTypeCode());
//
//            // ── Build participant identifiers ─────────────────────
//            PeppolIdentifierFactory idf = PeppolIdentifierFactory.INSTANCE;
//
//            // C1/C2 sender — our AP on behalf of the seller
//            IParticipantIdentifier senderPid =
//                    idf.createParticipantIdentifierWithDefaultScheme(
//                            OMAN_SCHEME + ":" + invoice.getSellerVatin());
//
//            // C3/C4 receiver — buyer's participant ID
//            IParticipantIdentifier receiverPid =
//                    idf.createParticipantIdentifierWithDefaultScheme(
//                            OMAN_SCHEME + ":" + invoice.getBuyerVatin());
//
//            // ── Select document type identifier ───────────────────
//            String docTypeId = "381".equals(invoice.getInvoiceTypeCode())
//                    ? DOCTYPE_CREDIT_NOTE
//                    : DOCTYPE_INVOICE;
//
//            // ── Get signed XML bytes ───────────────────────────────
//            byte[] xmlBytes = ctx.getSignedXml().getBytes(StandardCharsets.UTF_8);
//
//            // ── Send via phase4 AS4 ───────────────────────────────
//            EAS4UserMessageSendResult result =
//                    Phase4PeppolSender.builder()
//                            .cryptoFactory(as4CryptoFactory)
//                            .documentTypeID(
//                                    idf.createDocumentTypeIdentifier(
//                                            "busdox-docid-qns", docTypeId))
//                            .processID(
//                                    idf.createProcessIdentifier(
//                                            "cenbii-procid-ubl", PROCESS_ID))
//                            .senderParticipantID(senderPid)
//                            .receiverParticipantID(receiverPid)
//                            // C2 = us (Baramej AP)
//                            .fromPartyID(apParticipantId)
//                            .fromRole(
//                                    "http://docs.oasis-open.org/ebxml-msg/" +
//                                            "ebms/v3.0/ns/core/200704/initiator")
//                            // Payload = signed invoice XML
//                            .payload(xmlBytes)
//                            // SMP lookup to find C3 endpoint
//                            .smpClient(new SMPClientReadOnly(URI.create(smpUrl)))
//                            .sendMessageAndCheckForReceipt();
//
//            // ── Handle result ─────────────────────────────────────
//            if (result == EAS4UserMessageSendResult.SUCCESS) {
//                String clearanceId = generateClearanceId(invoiceUuid);
//                ctx.setClearanceId(clearanceId);
//                log.info("AS4 sent successfully — uuid: {}, clearanceId: {}, result: {}",
//                        invoiceUuid, clearanceId, result);
//            } else {
//                throw new RuntimeException("AS4 send failed: " + result);
//            }
//
//        } catch (Exception e) {
//            log.error("OTA AS4 submission failed — uuid: {}, error: {}",
//                    invoiceUuid, e.getMessage(), e);
//            ctx.setShouldContinue(false);
//            ctx.setFailureStatus("OTA_FAILED");
//            ctx.setFailureReason("OTA AS4 submission failed: " + e.getMessage());
//        }
//    }

    private String generateClearanceId(String invoiceUuid) {
        String datePart = LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String uuidPart = invoiceUuid.replace("-", "")
                .substring(0, 8).toUpperCase();
        return "OTA-" + datePart + "-" + uuidPart;
    }
}