package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.domain.*;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceFinding;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.peppol.PeppolInvoiceSender;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.repository.TransmissionRepository;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.storage.MinioService;
import com.baramej.fawtara.tdd.TddSubmissionService;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.baramej.fawtara.domain.TransmissionEnums.*;

/**
 * TRANSMIT: one AS4 send per call, recorded as a Transmission row.
 * Idempotent: a document already SENT for this invoice is never sent again.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TransmissionService {

    private final InvoiceRepository invoiceRepository;
    private final TransmissionRepository transmissionRepository;
    private final InvoiceLifecycleService lifecycle;
    private final MinioService minioService;
    private final MinioProperties minioProperties;
    private final PeppolInvoiceSender invoiceSender;
    private final TddSubmissionService tddSubmissionService;
    private final OdooWebhookService odooWebhookService;

    @Value("${fawtara.peppol.mock-clearance:false}")
    private boolean mockNetwork;

    @Value("${fawtara.peppol.mls-timeout-minutes:20}")
    private long mlsTimeoutMinutes;

    @Value("${fawtara.peppol.ap-participant-id:0248:POM001182}")
    private String apParticipantId;

    private static final Set<InvoiceStatus> TRANSMITTABLE =
            Set.of(InvoiceStatus.TRANSMITTING, InvoiceStatus.AWAITING_MLS);

    private static final String TDD_DOCTYPE =
            "busdox-docid-qns::urn:peppol:schema:om-taxdata:1.0::TaxData##urn:peppol:taxdata:om-1::1.0";

    // ══ Invoice → C3 ═════════════════════════════════════════════

    public void transmitInvoice(String invoiceUuid) throws Exception {
        Invoice inv = load(invoiceUuid);
        if (!TRANSMITTABLE.contains(InvoiceStatus.of(inv.getStatus()))) {
            log.info("Invoice transmit skipped — {} is {}", invoiceUuid, inv.getStatus());
            return;
        }
        DeliveryStatus d = DeliveryStatus.valueOf(inv.getDeliveryStatus());
        if (d != DeliveryStatus.PENDING && d != DeliveryStatus.FAILED) {
            log.info("Invoice transmit skipped — {} delivery already {}", invoiceUuid, d);
            return;
        }

        boolean credit = "381".equals(inv.getInvoiceTypeCode()) || "261".equals(inv.getInvoiceTypeCode());
        DocKind kind = credit ? DocKind.CREDIT_NOTE : DocKind.INVOICE;
        if (alreadySent(invoiceUuid, kind)) return;

        String xml = new String(minioService.download(inv.getMinioXmlKey(), minioProperties.getBucketXml()),
                StandardCharsets.UTF_8);
        Transmission t = newTransmission(inv, kind, null, xml, inv.getMinioXmlKey());

        if (mockNetwork) {
            completeMock(t);
            lifecycle.updateDelivery(invoiceUuid, DeliveryStatus.AB, "mock", "mock network — transmission " + t.getTransmissionId());
            odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
            return;
        }

        try {
            PeppolInvoiceSender.Result r = invoiceSender.send(inv, xml, t.getTransmissionId());
            t.setSenderId(r.senderId());
            t.setReceiverId(r.receiverId());
            t.setDocumentTypeId(r.documentTypeId());
            t.setProcessId(r.processId());
            markSent(t);
            lifecycle.updateDelivery(invoiceUuid, DeliveryStatus.SENT, "as4",
                    "transmission " + t.getTransmissionId() + " — awaiting C3 MLS");
        } catch (PermanentFailureException e) {
            markFailed(t, e.getMessage());
            lifecycle.replaceFindings(invoiceUuid, FindingEnums.Source.AS4,
                    List.of(finding("AS4", e.getMessage(), t.getTransmissionId())));
            lifecycle.updateDelivery(invoiceUuid, DeliveryStatus.FAILED, "as4", e.getMessage());
        } catch (Exception e) {
            markFailed(t, e.getMessage());
            throw (e instanceof TransientFailureException tfe) ? tfe
                    : new TransientFailureException(e.getMessage(), e);
        }
        odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
    }

    // ══ TDD → C5 ═════════════════════════════════════════════════

    public void transmitTdd(String invoiceUuid) throws Exception {
        Invoice inv = load(invoiceUuid);
        if (!TRANSMITTABLE.contains(InvoiceStatus.of(inv.getStatus()))) {
            log.info("TDD transmit skipped — {} is {}", invoiceUuid, inv.getStatus());
            return;
        }
        TaxStatus ts = TaxStatus.valueOf(inv.getTaxStatus());
        if (ts != TaxStatus.PENDING && ts != TaxStatus.FAILED) {
            log.info("TDD transmit skipped — {} tax already {}", invoiceUuid, ts);
            return;
        }
        if (alreadySent(invoiceUuid, DocKind.TDD)) return;

        String tddXml = new String(minioService.download(inv.getMinioTddKey(), minioProperties.getBucketXml()),
                StandardCharsets.UTF_8);
        Transmission t = newTransmission(inv, DocKind.TDD, TddType.S, tddXml, inv.getMinioTddKey());
        t.setSenderId(apParticipantId);
        t.setDocumentTypeId(TDD_DOCTYPE);
        t.setProcessId("urn:peppol:taxreporting");

        if (mockNetwork) {
            completeMock(t);
            lifecycle.updateTax(invoiceUuid, TaxStatus.AB, "mock", "mock network — transmission " + t.getTransmissionId());
            odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
            return;
        }

        boolean ok;
        try {
            ok = tddSubmissionService.sendTddToTaxAuthority(tddXml, t.getTransmissionId());
        } catch (Exception e) {
            markFailed(t, e.getMessage());
            throw new TransientFailureException("TDD send error: " + e.getMessage(), e);
        }
        if (!ok) {
            markFailed(t, "TDD AS4 send not successful");
            throw new TransientFailureException("TDD AS4 send not successful — invoice " + invoiceUuid);
        }
        markSent(t);
        lifecycle.updateTax(invoiceUuid, TaxStatus.TDD_SENT, "as4",
                "transmission " + t.getTransmissionId() + " — awaiting C5 MLS");
        odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
    }

    // ══ Retries exhausted (called from DLT handler) ══════════════

    public void markExhausted(String invoiceUuid, DocKind kind, String detail) {
        String msg = "Transmission retries exhausted — " + detail;
        if (kind == DocKind.TDD) {
            lifecycle.replaceFindings(invoiceUuid, FindingEnums.Source.AS4, List.of(finding("TDD_RETRY_EXHAUSTED", msg, null)));
            lifecycle.updateTax(invoiceUuid, TaxStatus.FAILED, "pipeline", msg);
        } else {
            lifecycle.replaceFindings(invoiceUuid, FindingEnums.Source.AS4, List.of(finding("AS4_RETRY_EXHAUSTED", msg, null)));
            lifecycle.updateDelivery(invoiceUuid, DeliveryStatus.FAILED, "pipeline", msg);
        }
        odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
    }

    // ── Helpers ───────────────────────────────────────────────────

    private boolean alreadySent(String invoiceUuid, DocKind kind) {
        boolean sent = transmissionRepository
                .findFirstByInvoiceUuidAndDocKindAndDirectionOrderByCreatedAtDesc(
                        invoiceUuid, kind.name(), Direction.OUTBOUND.name())
                .map(t -> TxStatus.SENT.name().equals(t.getStatus()))
                .orElse(false);
        if (sent) log.info("{} for invoice {} already SENT — duplicate message ignored", kind, invoiceUuid);
        return sent;
    }

    private Transmission newTransmission(Invoice inv, DocKind kind, TddType tddType, String payload, String payloadKey) {
        long previous = transmissionRepository.findByInvoiceUuidOrderByCreatedAtAsc(inv.getInvoiceUuid())
                .stream().filter(x -> kind.name().equals(x.getDocKind())).count();
        return transmissionRepository.save(Transmission.builder()
                .transmissionId(UUID.randomUUID().toString())
                .invoiceUuid(inv.getInvoiceUuid())
                .clientId(inv.getClientId())
                .environment(inv.getEnvironment())
                .direction(Direction.OUTBOUND.name())
                .docKind(kind.name())
                .tddType(tddType != null ? tddType.name() : null)
                .attempt((int) previous + 1)
                .status(TxStatus.PENDING.name())
                .payloadSha256(sha256(payload))
                .payloadKey(payloadKey)
                .build());
    }

    private void markSent(Transmission t) {
        t.setStatus(TxStatus.SENT.name());
        t.setSentAt(LocalDateTime.now());
        t.setMlsDueAt(LocalDateTime.now().plusMinutes(mlsTimeoutMinutes));
        t.setErrorDetail(null);
        transmissionRepository.save(t);
    }

    private void markFailed(Transmission t, String error) {
        t.setStatus(TxStatus.FAILED.name());
        t.setErrorDetail(error);
        transmissionRepository.save(t);
    }

    private void completeMock(Transmission t) {
        t.setStatus(TxStatus.SENT.name());
        t.setSentAt(LocalDateTime.now());
        t.setMlsCode("AB");
        t.setMlsReceivedAt(LocalDateTime.now());
        t.setCounterpartAp("MOCK");
        transmissionRepository.save(t);
    }

    private InvoiceFinding finding(String ruleId, String message, String transmissionId) {
        return InvoiceFinding.builder()
                .severity(FindingEnums.Severity.ERROR.name())
                .ruleId(ruleId).message(message).transmissionId(transmissionId).build();
    }

    private Invoice load(String uuid) {
        return invoiceRepository.findByInvoiceUuid(uuid)
                .orElseThrow(() -> new PermanentFailureException("Invoice not found: " + uuid));
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { return null; }
    }
}