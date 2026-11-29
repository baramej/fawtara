package com.baramej.fawtara.inbound;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.domain.FindingEnums;
import com.baramej.fawtara.entity.*;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.peppol.MlsSender;
import com.baramej.fawtara.pipeline.PermanentFailureException;
import com.baramej.fawtara.pipeline.TransientFailureException;
import com.baramej.fawtara.repository.*;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.storage.MinioService;
import com.baramej.fawtara.tdd.ReceivedInvoiceExtractor;
import com.baramej.fawtara.tdd.TddBuilderService;
import com.baramej.fawtara.tdd.TddSubmissionService;
import com.baramej.fawtara.validation.OfficialValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * SA §6.2 / §6.6 — C3 processing of a received invoice, in idempotent steps:
 *   1. validate (official PINT-OM) + extract metadata
 *   2. deliver to C4 (Step 4.2 adds Odoo / client webhook confirmation → AP)
 *   3. MLS to C2 — AFTER delivery: AB/AP, or RE (invalid / receiver not served)
 *   4. role-02 TDD to C5 — only for valid + delivered documents
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InboundProcessor {

    private final ReceivedDocumentRepository receivedRepository;
    private final ClientRepository clientRepository;
    private final TransmissionRepository transmissionRepository;
    private final InvoiceFindingRepository findingRepository;
    private final InvoiceLifecycleService lifecycle;     // findings + events (keyed by received_uuid)
    private final OfficialValidator validator;
    private final ReceivedInvoiceExtractor extractor;
    private final MlsSender mlsSender;
    private final MinioService minioService;
    private final MinioProperties minioProperties;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final PeppolProperties props;
    private final TddBuilderService tddBuilder;
    private final TddSubmissionService tddSubmission;
    private final InboundDeliveryService delivery;
    private final ReceivedPushService push;
    private final com.baramej.fawtara.imports.ImportService importService;
    private final com.baramej.fawtara.config.ImportProperties importProps;

    // ══ Steps 1–3 ════════════════════════════════════════════════

    public void process(String receivedUuid) throws Exception {
        ReceivedDocument d = load(receivedUuid);
        String xml = new String(minioService.download(d.getPayloadKey(), minioProperties.getBucketXml()),
                StandardCharsets.UTF_8);

        // ── 1. Validate + extract (once) ──
        // ── 1. Validate + extract (once) ──
        if ("RECEIVED".equals(d.getStatus())) {
            Element root = parse(xml);
            boolean foreign = importService.isForeignSeller(root);
            boolean lenient = foreign && importProps.isLenientForeignValidation();

            OfficialValidator.Result result = validator.validate(
                    d.getSelfBilling() ? OfficialValidator.Profile.SELF_BILLING : OfficialValidator.Profile.BILLING, xml);
            List<InvoiceFinding> findings = OfficialValidator.toInvoiceFindings(result);
            if (lenient) findings.forEach(f -> { if ("ERROR".equals(f.getSeverity())) f.setSeverity("WARNING"); });
            lifecycle.replaceFindings(receivedUuid, FindingEnums.Source.PINT, findings);

            try {
                applyMetadata(d, extractor.extractForTdd(root));
            } catch (Exception e) {
                log.warn("Inbound {} — metadata extraction failed: {}", receivedUuid, e.getMessage());
            }
            if (foreign) {   // SA §6.5 — import: TDD comes from a self-billed PINT, not from this invoice
                d.setIsImport(true);
                d.setImportType(importService.guessType(root));
                d.setImportStatus("ACTION_REQUIRED");
            }

            String newStatus;
            String reason = null;
            if (!result.isValid() && !lenient) {
                newStatus = "REJECTED";
                reason = result.fatalCount() + " PINT-OM rule(s) failed";
            } else if (d.getClientId() == null && !props.isAcceptUnknownReceivers()) {
                newStatus = "REJECTED";
                reason = "Receiver " + d.getReceiverParticipant() + " is not served by this Access Point";
                lifecycle.replaceFindings(receivedUuid, FindingEnums.Source.SYSTEM, List.of(InvoiceFinding.builder()
                        .severity("ERROR").ruleId("RECEIVER_UNKNOWN").statusReasonCode("FD").message(reason).build()));
            } else {
                newStatus = "VALIDATED";
            }
            if ("REJECTED".equals(newStatus)) d.setTaxStatus("NOT_APPLICABLE");
            save(d, newStatus, reason);
            lifecycle.note(receivedUuid, "VALIDATION", "pipeline", newStatus + (reason != null ? " — " + reason : "")
                    + (foreign ? " — foreign supplier, import (SA §6.5)"
                    + (result.isValid() ? "" : ", " + result.fatalCount() + " PINT-OM rule(s) recorded as warnings") : ""));
        }

        // ── 2. Deliver to C4 — push (WEBHOOK/ODOO) or pull (API) ──
        if ("VALIDATED".equals(d.getStatus())) {
            delivery.attempt(receivedUuid, false);
            d = load(receivedUuid);
        }
        if ("DELIVERING".equals(d.getStatus())) {
            log.info("Inbound {} — awaiting delivery confirmation (attempts {}, next {}, deadline {})",
                    receivedUuid, d.getDeliveryAttempts(), d.getNextDeliveryAt(), d.getDeliveryDeadline());
            return;   // resumed by InboundDeliveryService.watchdog or POST /received/{id}/ack
        }

        // ── 3. MLS to C2 (after delivery): AP = confirmed by C4, AB = handed over/available, RE ──
        if (d.getMlsSentAt() == null && ("DELIVERED".equals(d.getStatus()) || "REJECTED".equals(d.getStatus()))) {
            String code = "REJECTED".equals(d.getStatus()) ? "RE"
                    : (d.getDeliveryConfirmedAt() != null ? "AP" : "AB");
            sendMls(d, code);
            push.notifyUpdated(receivedUuid, "received.mls");
        }

        // ── 4. Schedule role-02 TDD (valid + delivered only, SA §6.6) ──
        // ── 4. TDD: role-02 TDD for domestic invoices; imports wait for the self-billed PINT (SA §6.5) ──
        if ("DELIVERED".equals(d.getStatus()) && "PENDING".equals(d.getTaxStatus())) {
            final ReceivedDocument doc = d;
            if (Boolean.TRUE.equals(doc.getIsImport())) {
                doc.setTaxStatus("IMPORT_PENDING");
                receivedRepository.save(doc);
                lifecycle.note(receivedUuid, "IMPORT_PENDING", "pipeline",
                        "Foreign supplier — complete the import details to report the self-billed TDD");
                push.notifyUpdated(receivedUuid, "received.import_required");
            } else {
                doc.setTaxStatus("SCHEDULED");
                transactionTemplate.executeWithoutResult(tx -> {
                    receivedRepository.save(doc);
                    outboxService.enqueue(receivedUuid, Topics.INBOUND_TDD,
                            doc.getBuyerVatin() != null ? doc.getBuyerVatin() : "unknown", receivedUuid);
                });
            }
        }
    }

    private void sendMls(ReceivedDocument d, String code) throws Exception {
        List<MlsSender.MlsLine> lines = new ArrayList<>();
        if ("RE".equals(code)) {
            for (InvoiceFinding f : findingRepository.findByInvoiceUuidAndActiveTrueOrderByIdAsc(d.getReceivedUuid())) {
                if ("ERROR".equals(f.getSeverity())) {
                    lines.add(new MlsSender.MlsLine(f.getRuleId(), f.getMessage(),
                            f.getStatusReasonCode() != null ? f.getStatusReasonCode() : "BV"));
                }
            }
        }

        String mlsTxId;
        if (props.isMockClearance()) {
            mlsTxId = UUID.randomUUID().toString();
            log.info("Mock network — MLS {} for {} not transmitted", code, d.getReceivedUuid());
        } else {
            mlsTxId = mlsSender.send(new MlsSender.Request(
                    d.getReceiverScheme(), d.getReceiverValue(), d.getSbdhInstanceId(), code, lines,
                    d.getSenderAp(), decode(d.getSenderApCert()),
                    d.getMlsToScheme(), d.getMlsToParticipant(), d.getMlsToSpid()));
        }

        transmissionRepository.save(Transmission.builder()
                .transmissionId(mlsTxId)
                .receivedUuid(d.getReceivedUuid())
                .clientId(d.getClientId())
                .environment(d.getEnvironment())
                .direction("OUTBOUND")
                .docKind("MLS")
                .senderId(d.getReceiverParticipant())
                .receiverId(d.getMlsToParticipant())
                .counterpartAp(d.getSenderAp())
                .status("SENT")
                .sentAt(LocalDateTime.now())
                .mlsCode(code)
                .build());

        d.setMlsCode(code);
        d.setMlsSentAt(LocalDateTime.now());
        d.setMlsTransmissionId(mlsTxId);
        receivedRepository.save(d);
        lifecycle.note(d.getReceivedUuid(), "MLS_SENT", "pipeline",
                "MLS " + code + " sent to " + d.getMlsToParticipant() + (lines.isEmpty() ? "" : " with " + lines.size() + " reason(s)"));
    }

    // ══ Step 4 — role-02 TDD to C5 ═══════════════════════════════

    public void sendTdd(String receivedUuid) throws Exception {
        ReceivedDocument d = load(receivedUuid);
        if (!"SCHEDULED".equals(d.getTaxStatus()) && !"FAILED".equals(d.getTaxStatus())) {
            log.info("Inbound TDD skipped — {} tax status {}", receivedUuid, d.getTaxStatus());
            return;
        }
        boolean imp = Boolean.TRUE.equals(d.getIsImport());
        if (imp && d.getSbPayloadKey() == null) {
            throw new PermanentFailureException("Import " + receivedUuid + " has no self-billed document");
        }
        // Imports: report the self-billed PINT we generated; otherwise the received invoice itself
        String xml = new String(minioService.download(imp ? d.getSbPayloadKey() : d.getPayloadKey(),
                minioProperties.getBucketXml()), StandardCharsets.UTF_8);
        Invoice inv = extractor.extractForTdd(parse(xml));
        boolean sb = imp || Boolean.TRUE.equals(d.getSelfBilling());
        if (!imp) {
            boolean cn = "CREDIT_NOTE".equals(d.getDocKind());
            if (cn) inv.setInvoiceTypeCode(sb ? "261" : "381");
            else if (sb) inv.setInvoiceTypeCode("389");
        }
        String role = imp ? importProps.getReporterRole() : TddBuilderService.REPORTER_ROLE_RECEIVER;
        String tddType = imp && d.getTddRevision() != null ? d.getTddRevision() : "S";

        String receivingParty = props.getTaxAuthorityId();
        if (d.getClientId() != null) {
            String own = clientRepository.findByClientId(d.getClientId()).map(Client::getTaxAuthorityId).orElse(null);
            if (own != null && !own.isBlank()) receivingParty = own;
        }

        TddBuilderService.TddResult tdd = tddBuilder.buildTdd(inv, inv.getInvoiceUuidV5(), xml, receivingParty,
                role, sb, tddType);

        OfficialValidator.Result check = validator.validate(OfficialValidator.Profile.TDD, tdd.tddXml());
        if (!check.isValid()) {
            lifecycle.replaceFindings(receivedUuid, FindingEnums.Source.TDD, OfficialValidator.toInvoiceFindings(check));
            d.setTaxStatus("FAILED");
            if (imp) d.setImportStatus("ACTION_REQUIRED");
            d.setErrorDetail(check.fatalCount() + " TDD rule(s) failed");
            receivedRepository.save(d);
            throw new PermanentFailureException("TDD invalid for " + receivedUuid);
        }

        String key = minioService.uploadObject(imp ? "import-tdd" : "received-tdd", d.getBuyerVatin(),
                receivedUuid + "-" + tddType + ".xml", tdd.tddXml().getBytes(StandardCharsets.UTF_8), "application/xml");
        Transmission t = transmissionRepository.save(Transmission.builder()
                .transmissionId(UUID.randomUUID().toString())
                .receivedUuid(receivedUuid)
                .clientId(d.getClientId())
                .environment(d.getEnvironment())
                .direction("OUTBOUND").docKind("TDD").tddType(tddType)
                .senderId(props.getApParticipantId())
                .receiverId(props.getC5Participant())
                .documentTypeId("busdox-docid-qns::urn:peppol:schema:om-taxdata:1.0::TaxData##urn:peppol:taxdata:om-1::1.0")
                .processId("urn:peppol:taxreporting")
                .status("PENDING")
                .payloadKey(key)
                .build());

        if (props.isMockClearance()) {
            t.setStatus("SENT"); t.setSentAt(LocalDateTime.now());
            t.setMlsCode("AB"); t.setMlsReceivedAt(LocalDateTime.now()); t.setCounterpartAp("MOCK");
            transmissionRepository.save(t);
            d.setTaxStatus("AB");
            if (imp) d.setImportStatus("REPORTED");
        } else {
            boolean ok;
            try {
                ok = tddSubmission.sendTddToTaxAuthority(tdd.tddXml(), t.getTransmissionId());
            } catch (Exception e) {
                t.setStatus("FAILED"); t.setErrorDetail(e.getMessage()); transmissionRepository.save(t);
                throw new TransientFailureException("TDD send error: " + e.getMessage(), e);
            }
            if (!ok) {
                t.setStatus("FAILED"); t.setErrorDetail("AS4 send not successful"); transmissionRepository.save(t);
                throw new TransientFailureException("TDD AS4 send not successful — " + receivedUuid);
            }
            t.setStatus("SENT");
            t.setSentAt(LocalDateTime.now());
            t.setMlsDueAt(LocalDateTime.now().plusMinutes(props.getMlsTimeoutMinutes()));
            transmissionRepository.save(t);
            d.setTaxStatus("TDD_SENT");
        }
        d.setTddUuid(tdd.tddUuid());
        receivedRepository.save(d);
        lifecycle.note(receivedUuid, "TDD_SENT", "pipeline",
                (imp ? "Import TDD " : "Role-02 TDD ") + tddType + " " + tdd.tddUuid()
                        + " (role " + role + ") — transmission " + t.getTransmissionId());
        push.notifyUpdated(receivedUuid, "received.tax_status");
    }

    public void markExhausted(String receivedUuid, boolean tddStage, String detail) {
        receivedRepository.findByReceivedUuid(receivedUuid).ifPresent(d -> {
            if (tddStage) d.setTaxStatus("FAILED");
            d.setErrorDetail((tddStage ? "TDD" : "Processing") + " retries exhausted — " + detail);
            receivedRepository.save(d);
            lifecycle.note(receivedUuid, tddStage ? "TDD_FAILED" : "PROCESSING_FAILED", "pipeline", detail);
        });
    }

    // ── helpers ───────────────────────────────────────────────────

    private void applyMetadata(ReceivedDocument d, Invoice inv) {
        d.setInvoiceNumber(inv.getInvoiceNumber());
        d.setInvoiceTypeCode(inv.getInvoiceTypeCode());
        d.setInvoiceUuidV5(inv.getInvoiceUuidV5());
        d.setIssueDate(inv.getIssueDate());
        d.setCurrencyCode(inv.getCurrencyCode());
        d.setSellerVatin(inv.getSellerVatin());
        d.setSellerName(inv.getSellerName());
        d.setBuyerVatin(inv.getBuyerVatin());
        d.setBuyerName(inv.getBuyerName());
        d.setTotalExclTax(inv.getTotalAmountWithoutTax());
        d.setTotalTax(inv.getTotalTaxAmount());
        BigDecimal ex = inv.getTotalAmountWithoutTax() == null ? BigDecimal.ZERO : inv.getTotalAmountWithoutTax();
        BigDecimal tx = inv.getTotalTaxAmount() == null ? BigDecimal.ZERO : inv.getTotalTaxAmount();
        d.setTotalInclTax(ex.add(tx));
    }

    private void save(ReceivedDocument d, String status, String errorDetail) {
        d.setStatus(status);
        if (errorDetail != null) d.setErrorDetail(errorDetail);
        receivedRepository.save(d);
    }

    private ReceivedDocument load(String uuid) {
        return receivedRepository.findByReceivedUuid(uuid)
                .orElseThrow(() -> new PermanentFailureException("Received document not found: " + uuid));
    }

    private static Element parse(String xml) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .getDocumentElement();
    }

    private static X509Certificate decode(String b64) {
        try {
            if (b64 == null) return null;
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(b64)));
        } catch (Exception e) {
            return null;
        }
    }
}