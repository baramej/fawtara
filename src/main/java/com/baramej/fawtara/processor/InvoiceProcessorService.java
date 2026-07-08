package com.baramej.fawtara.processor;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import com.baramej.fawtara.processor.stage.*;
import com.baramej.fawtara.repository.*;
import com.baramej.fawtara.storage.MinioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

/**
 * does the full invoice processing pipeline.
 *
 * Each stage is a separate class with a single responsibility.
 * If any stage fails:
 *   - Invoice status is updated to the failure status
 *   - Error detail is stored
 *   - Processing stops
 *   - Exception is thrown so Kafka retries
 *
 * Stages run in order:
 *   1. Load invoice from DB
 *   2. Business validation
 *   3. UUID v5 generation
 *   4. UBL 2.1 XML building
 *   5. Schematron validation
 *   6. XMLDSig signing
 *   7. QR code generation
 *   8. Mock OTA submission
 *   9. Publish cleared event
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceProcessorService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final InvoiceVatBreakdownRepository vatBreakdownRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    // Stages
    private final BusinessValidationStage businessValidationStage;
    private final UuidGenerationStage uuidGenerationStage;
    private final XmlBuilderStage xmlBuilderStage;
    private final SchematronStage schematronStage;
    private final XmlSigningStage xmlSigningStage;
    private final QrCodeStage qrCodeStage;
    private final MockOtaStage mockOtaStage;
    private final MinioService minioService;


    @Transactional
    public void process(String invoiceUuid) throws Exception {

        log.info("Starting processing pipeline — uuid: {}", invoiceUuid);

        // Stage 1  Load invoice from PostgreSQL
        Invoice invoice = invoiceRepository
                .findByInvoiceUuid(invoiceUuid)
                .orElseThrow(() -> new RuntimeException(
                        "Invoice not found in DB: " + invoiceUuid));

        List<InvoiceLine> lines = invoiceLineRepository
                .findByInvoiceUuidOrderByLineIdAsc(invoiceUuid);

        List<InvoiceVatBreakdown> vatBreakdown = vatBreakdownRepository
                .findByInvoiceUuid(invoiceUuid);

        // Update status to PROCESSING
        invoice.setStatus("PROCESSING");
        invoiceRepository.save(invoice);

        log.info("Invoice loaded — uuid: {}, number: {}, lines: {}, type: {}",
                invoiceUuid,
                invoice.getInvoiceNumber(),
                lines.size(),
                invoice.getInvoiceTypeCode());

        //  Build context
        ProcessingContext ctx = ProcessingContext.builder()
                .invoice(invoice)
                .lines(lines)
                .vatBreakdown(vatBreakdown)
                .shouldContinue(true)
                .build();

        //  Stage 2 — Business validation ─
        log.info("Stage 2 — Business validation — uuid: {}", invoiceUuid);
        businessValidationStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        //  Stage 3 — UUID v5 generation
        log.info("Stage 3 — UUID v5 generation — uuid: {}", invoiceUuid);
        uuidGenerationStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // Persist UUID v5 back to invoice
        invoice.setInvoiceUuidV5(ctx.getInvoiceUuidV5());
        invoiceRepository.save(invoice);

        //  Stage 4  Build UBL 2.1 XML ─
        log.info("Stage 4  UBL XML building  uuid: {}", invoiceUuid);
        xmlBuilderStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        log.info("Debug xml:\n{}", ctx.getUnsignedXml());

        //  Stage 5  Schematron validation ─
        log.info("Stage 5  Schematron validation  uuid: {}", invoiceUuid);
        schematronStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        //  Stage 6  XMLDSig signing
        log.info("Stage 6  XMLDSig signing  uuid: {}", invoiceUuid);
        xmlSigningStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        //  Stage 7  QR code generation
        log.info("Stage 7  QR code generation  uuid: {}", invoiceUuid);
        qrCodeStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }




        // Persist QR to invoice
        invoice.setMinioQrKey("pending/qr/" + invoice.getInvoiceUuid() + ".png");
        invoiceRepository.save(invoice);

        //  Stage 8  Mock OTA submission ─
        log.info("Stage 8  OTA submission  uuid: {}", invoiceUuid);
        mockOtaStage.execute(ctx);
        if (!ctx.isShouldContinue()) {
            handleFailure(invoice, ctx);
            return;
        }

        // ── Stage 9 — Mark cleared ─────────────────────────────────

// Upload signed XML to MinIO
        String xmlKey = minioService.uploadSignedXml(
                invoice.getCompanyVatin(),
                invoiceUuid,
                ctx.getSignedXml());

// Upload QR code to MinIO
        String qrKey = minioService.uploadQrCode(
                invoice.getCompanyVatin(),
                invoiceUuid,
                ctx.getQrCodeBase64());

        invoice.setStatus("CLEARED");
        invoice.setClearanceId(ctx.getClearanceId());
        invoice.setMinioXmlKey(xmlKey);
        invoice.setMinioQrKey(qrKey);
        invoiceRepository.save(invoice);

        log.info("Invoice CLEARED — uuid: {}, clearanceId: {}, " +
                        "xmlKey: {}, qrKey: {}",
                invoiceUuid,
                ctx.getClearanceId(),
                xmlKey,
                qrKey);

        //  Stage 10  Publish cleared event
        kafkaTemplate.send(
                "invoices.processed",
                invoice.getCompanyVatin(),
                invoiceUuid
        );

        log.info("Cleared event published to invoices.processed  uuid: {}",
                invoiceUuid);
    }

    private void handleFailure(Invoice invoice, ProcessingContext ctx) {
        log.error("Processing failed  uuid: {}, status: {}, reason: {}",
                invoice.getInvoiceUuid(),
                ctx.getFailureStatus(),
                ctx.getFailureReason());

        invoice.setStatus(ctx.getFailureStatus() != null
                ? ctx.getFailureStatus()
                : "FAILED_PERMANENT");
        invoice.setErrorDetail(ctx.getFailureReason());
        invoiceRepository.save(invoice);

        // Throw to trigger Kafka retry
        throw new RuntimeException(
                "Invoice processing failed: " + ctx.getFailureReason());
    }
}