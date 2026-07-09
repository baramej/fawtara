package com.baramej.fawtara.processor;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import com.baramej.fawtara.processor.stage.*;
import com.baramej.fawtara.repository.*;
import com.baramej.fawtara.storage.MinioService;
import org.springframework.transaction.annotation.Propagation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Invoice processing pipeline.
 *
 * Stages:
 *   1.  Load from DB
 *   2.  Business validation
 *   3.  UUID v5 generation (BTOM-002)
 *   4.  UBL 2.1 XML building (Invoice or Credit Note)
 *   4B. TDD (Tax Data Document) building
 *   5.  Schematron validation
 *   6.  XMLDSig signing
 *   7.  QR code generation
 *   8.  OTA submission (mock until G3 certificate)
 *   9.  MinIO storage + DB update
 *   10. Publish cleared event to Kafka
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceProcessorService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final InvoiceVatBreakdownRepository vatBreakdownRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final MinioService minioService;

    // Stages
    private final BusinessValidationStage businessValidationStage;
    private final UuidGenerationStage uuidGenerationStage;
    private final XmlBuilderStage xmlBuilderStage;
    private final TddStage tddStage;
    private final SchematronStage schematronStage;
    private final XmlSigningStage xmlSigningStage;
    private final QrCodeStage qrCodeStage;
    private final MockOtaStage mockOtaStage;
    private final InvoiceStatusService invoiceStatusService;


    @Transactional
    public void process(String invoiceUuid) throws Exception {
        log.info("Pipeline start — uuid: {}", invoiceUuid);

        // ── Stage 1 — Load ────────────────────────────────────────
        Invoice invoice = invoiceRepository
                .findByInvoiceUuid(invoiceUuid)
                .orElseThrow(() -> new RuntimeException(
                        "Invoice not found: " + invoiceUuid));

        List<InvoiceLine> lines = invoiceLineRepository
                .findByInvoiceUuidOrderByLineIdAsc(invoiceUuid);

        List<InvoiceVatBreakdown> vatBreakdown =
                vatBreakdownRepository.findByInvoiceUuid(invoiceUuid);

        invoice.setStatus("PROCESSING");
        invoiceRepository.save(invoice);

        log.info("Invoice loaded — uuid: {}, number: {}, " +
                        "type: {}, lines: {}",
                invoiceUuid,
                invoice.getInvoiceNumber(),
                invoice.getInvoiceTypeCode(),
                lines.size());

        ProcessingContext ctx = ProcessingContext.builder()
                .invoice(invoice)
                .lines(lines)
                .vatBreakdown(vatBreakdown)
                .shouldContinue(true)
                .build();

        // ── Stage 2 — Business validation ────────────────────────
        log.info("Stage 2 — Business validation — uuid: {}",
                invoiceUuid);
        businessValidationStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 3 — UUID v5 ─────────────────────────────────────
        log.info("Stage 3 — UUID v5 — uuid: {}", invoiceUuid);
        uuidGenerationStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }
        invoice.setInvoiceUuidV5(ctx.getInvoiceUuidV5());
        invoiceRepository.save(invoice);

        // ── Stage 4 — XML building ────────────────────────────────
        log.info("Stage 4 — XML building ({}) — uuid: {}",
                invoice.getInvoiceTypeCode(), invoiceUuid);
        xmlBuilderStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 4B — TDD building ───────────────────────────────
        // Non-blocking: TDD failure does not stop invoice processing
        log.info("Stage 4B — TDD building — uuid: {}", invoiceUuid);
        tddStage.execute(ctx);
        // TDD UUID persisted below after clearance

        // ── Stage 5 — Schematron ──────────────────────────────────
        log.info("Stage 5 — Schematron — uuid: {}", invoiceUuid);
        schematronStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 6 — Signing ─────────────────────────────────────
        log.info("Stage 6 — XMLDSig signing — uuid: {}", invoiceUuid);
        xmlSigningStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 7 — QR code ─────────────────────────────────────
        log.info("Stage 7 — QR code — uuid: {}", invoiceUuid);
        qrCodeStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 8 — OTA submission ──────────────────────────────
        log.info("Stage 8 — OTA submission — uuid: {}", invoiceUuid);
        mockOtaStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 9 — Store + mark cleared ───────────────────────
        String xmlKey = minioService.uploadSignedXml(
                invoice.getCompanyVatin(),
                invoiceUuid,
                ctx.getSignedXml());

        String qrKey = minioService.uploadQrCode(
                invoice.getCompanyVatin(),
                invoiceUuid,
                ctx.getQrCodeBase64());

        // Upload TDD to MinIO if built successfully
        String tddKey = null;
        if (ctx.getTddXml() != null) {
            tddKey = minioService.uploadTdd(
                    invoice.getCompanyVatin(),
                    invoiceUuid,
                    ctx.getTddXml());
        }

        invoice.setStatus("CLEARED");
        invoice.setClearanceId(ctx.getClearanceId());
        invoice.setMinioXmlKey(xmlKey);
        invoice.setMinioQrKey(qrKey);
        invoice.setMinioTddKey(tddKey);
        invoice.setTddUuid(ctx.getTddUuid());
        invoiceRepository.save(invoice);

        log.info("Invoice CLEARED — uuid: {}, clearanceId: {}, " +
                        "xmlKey: {}, qrKey: {}, tddKey: {}",
                invoiceUuid,
                ctx.getClearanceId(),
                xmlKey, qrKey, tddKey);

        // ── Stage 10 — Publish event ──────────────────────────────
        kafkaTemplate.send(
                "invoices.processed",
                invoice.getCompanyVatin(),
                invoiceUuid);

        log.info("Cleared event published — uuid: {}", invoiceUuid);
    }

    private void handleFailure(Invoice invoice,
                               ProcessingContext ctx) {
        log.error("Pipeline failed — uuid: {}, status: {}, reason: {}",
                invoice.getInvoiceUuid(),
                ctx.getFailureStatus(),
                ctx.getFailureReason());

        // Call through the injected bean, NOT via "this" — otherwise
        // Spring's proxy is bypassed and REQUIRES_NEW is silently ignored
        invoiceStatusService.saveFailureStatus(
                invoice.getInvoiceUuid(),
                ctx.getFailureStatus() != null
                        ? ctx.getFailureStatus()
                        : "FAILED_PERMANENT",
                ctx.getFailureReason());

        throw new RuntimeException(
                "Invoice processing failed: " + ctx.getFailureReason());
    }

    /**
     * Persists the failure status in its own independent transaction
     * (REQUIRES_NEW), so it survives even though the caller's
     * transaction rolls back due to the exception thrown right after.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailureStatus(String invoiceUuid, String status, String errorDetail) {
        invoiceRepository.findByInvoiceUuid(invoiceUuid).ifPresent(inv -> {
            inv.setStatus(status);
            inv.setErrorDetail(errorDetail);
            invoiceRepository.save(inv);
        });
    }
}