package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.domain.FindingEnums;
import com.baramej.fawtara.domain.InvoiceStatus;
import com.baramej.fawtara.entity.*;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.processor.ProcessingContext;
import com.baramej.fawtara.processor.stage.*;
import com.baramej.fawtara.repository.*;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.storage.MinioService;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PREPARE: everything that happens before the network.
 * Idempotent — only QUEUED (or PROCESSING after a crash) invoices are processed.
 * No network call runs inside a DB transaction.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoicePrepareService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final InvoiceVatBreakdownRepository vatBreakdownRepository;
    private final InvoiceEventRepository eventRepository;
    private final InvoiceLifecycleService lifecycle;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final MinioService minioService;
    private final OdooWebhookService odooWebhookService;

    private final BusinessValidationStage businessValidationStage;
    private final UuidGenerationStage uuidGenerationStage;
    private final XmlBuilderStage xmlBuilderStage;
    private final TddStage tddStage;
    private final OfficialValidationStage officialValidationStage;
    private final XmlSigningStage xmlSigningStage;
    private final QrCodeStage qrCodeStage;
    private final RoutingService routingService;
    private final com.baramej.fawtara.qr.SellerUuidService sellerUuidService;
    private final com.baramej.fawtara.config.QrProperties qrProperties;

    private static final Pattern RULE_ID = Pattern.compile("^\\s*\\[?([A-Z]{2,4}(?:-[A-Z0-9]+)+)\\]?\\s*[:\\]]?");

    public void prepare(String invoiceUuid) throws Exception {
        Invoice invoice = invoiceRepository.findByInvoiceUuid(invoiceUuid)
                .orElseThrow(() -> new PermanentFailureException("Invoice not found: " + invoiceUuid));

        InvoiceStatus current = InvoiceStatus.of(invoice.getStatus());
        if (current != InvoiceStatus.QUEUED && current != InvoiceStatus.PROCESSING) {
            log.info("Prepare skipped — invoice {} already in status {}", invoiceUuid, invoice.getStatus());
            return;
        }

        Invoice moved = lifecycle.transition(invoiceUuid, InvoiceStatus.PROCESSING, "pipeline", null);
        if (com.baramej.fawtara.service.InvoiceStateMachine.isOperatorLocked(moved.getStatus())) {
            log.info("Prepare stopped — invoice {} is {}", invoiceUuid, moved.getStatus());
            return;
        }
        invoice.setStatus(InvoiceStatus.PROCESSING.name());

        ProcessingContext ctx = ProcessingContext.builder()
                .invoice(invoice)
                .lines(invoiceLineRepository.findByInvoiceUuidOrderByLineIdAsc(invoiceUuid))
                .vatBreakdown(vatBreakdownRepository.findByInvoiceUuid(invoiceUuid))
                .shouldContinue(true)
                .build();

        // ── Stages (all local, deterministic) ─────────────────────
        if (!step("Business validation", businessValidationStage::execute, ctx)) { fail(invoiceUuid, ctx); return; }

        // Routing before XML — buyer EndpointID depends on it. Lookup outage → exception → retry topic.
        RoutingService.RoutingDecision route = routingService.decide(invoice);
        invoice.setRoutingScenario(route.scenario().name());
        invoice.setReceiverParticipantId(route.receiverParticipantId());
        // BTOM-004 Seller UUID — B2C (IBR-173-OM): compute if missing, verify if supplied by C1
        if (route.scenario() == com.baramej.fawtara.domain.RoutingScenario.B2C) {
            String computed = sellerUuidService.compute(invoice);
            String given = invoice.getSellerUuid();
            if (given == null || given.isBlank()) {
                invoice.setSellerUuid(computed);
            } else if (!given.trim().equalsIgnoreCase(computed)) {
                String msg = "Seller UUID (BTOM-004) " + given + " does not match the SA App. D formula — expected "
                        + computed + " for input [" + com.baramej.fawtara.qr.OmanQrCode
                        .sellerUuidInput(sellerUuidService.fieldsFor(invoice)) + "]";
                if (qrProperties.isEnforceSellerUuid()) {
                    ctx.setShouldContinue(false);
                    ctx.setFailureStatus("VALIDATION_FAILED");
                    ctx.setFailureReason("IBR-173-OM: " + msg);
                    fail(invoiceUuid, ctx);
                    return;
                }
                lifecycle.replaceFindings(invoiceUuid, FindingEnums.Source.BUSINESS, List.of(
                        InvoiceFinding.builder()
                                .severity(FindingEnums.Severity.WARNING.name())
                                .ruleId("BTOM-004").message(msg).build()));
            }
        }
        if (!step("UUID v5", uuidGenerationStage::execute, ctx))                 { fail(invoiceUuid, ctx); return; }
        invoice.setInvoiceUuidV5(ctx.getInvoiceUuidV5());                         // in-memory only
        if (!step("XML build", xmlBuilderStage::execute, ctx))                   { fail(invoiceUuid, ctx); return; }

        step("TDD build", tddStage::execute, ctx);
        if (ctx.getTddXml() == null) {                                           // TDD is mandatory
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("TDD_BUILD_FAILED");
            ctx.setFailureReason("TDD could not be built — see server log for invoice " + invoiceUuid);
            fail(invoiceUuid, ctx);
            return;
        }

        boolean valid = step("Official validation", officialValidationStage::execute, ctx);
        recordValidationFindings(invoiceUuid, ctx);
        if (!valid) { fail(invoiceUuid, ctx); return; }
        if (!step("Signing", xmlSigningStage::execute, ctx))     { fail(invoiceUuid, ctx); return; }
        if (!step("QR code", qrCodeStage::execute, ctx))         { fail(invoiceUuid, ctx); return; }

        // ── Store artefacts (MinIO errors are transient → exception → retry topic) ──
        String vatin  = invoice.getCompanyVatin();
        String xmlKey = minioService.uploadSignedXml(vatin, invoiceUuid, ctx.getSignedXml());
        String qrKey  = minioService.uploadQrCode(vatin, invoiceUuid, ctx.getQrCodeBase64());
        String tddKey = minioService.uploadTdd(vatin, invoiceUuid, ctx.getTddXml());

        // ── Commit result + schedule both transmissions atomically ──
        transactionTemplate.executeWithoutResult(tx -> {
            Invoice fresh = invoiceRepository.lockByInvoiceUuid(invoiceUuid).orElseThrow();
            String from = fresh.getStatus();
            fresh.setInvoiceUuidV5(ctx.getInvoiceUuidV5());
            fresh.setTddUuid(ctx.getTddUuid());
            fresh.setMinioXmlKey(xmlKey);
            fresh.setMinioQrKey(qrKey);
            fresh.setMinioTddKey(tddKey);
            fresh.setErrorDetail(null);
            fresh.setRoutingScenario(route.scenario().name());
            fresh.setReceiverParticipantId(route.receiverParticipantId());
            fresh.setSellerUuid(invoice.getSellerUuid());
            if (!route.sendToC3()) {
                fresh.setDeliveryStatus(com.baramej.fawtara.domain.DeliveryStatus.NOT_APPLICABLE.name());
            }
            boolean locked = com.baramej.fawtara.service.InvoiceStateMachine.isOperatorLocked(fresh.getStatus());
            if (!locked) fresh.setStatus(InvoiceStatus.TRANSMITTING.name());
            invoiceRepository.save(fresh);

            eventRepository.save(InvoiceEvent.builder()
                    .invoiceUuid(invoiceUuid).eventType("ROUTING")
                    .toStatus(route.scenario().name())
                    .actor("pipeline")
                    .detail(route.receiverParticipantId() + " — " + route.reason())
                    .build());

            if (locked) {
                eventRepository.save(InvoiceEvent.builder()
                        .invoiceUuid(invoiceUuid).eventType("PREPARED_WHILE_LOCKED")
                        .toStatus(fresh.getStatus()).actor("pipeline")
                        .detail("prepared — nothing scheduled; Release will queue the transmissions")
                        .build());
                return;
            }

            eventRepository.save(InvoiceEvent.builder()
                    .invoiceUuid(invoiceUuid).eventType("STATUS")
                    .fromStatus(from).toStatus(InvoiceStatus.TRANSMITTING.name())
                    .actor("pipeline")
                    .detail("prepared — uuidV5=" + ctx.getInvoiceUuidV5() + ", tddUuid=" + ctx.getTddUuid())
                    .build());

            if (route.sendToC3()) {
                outboxService.enqueue(invoiceUuid, Topics.INVOICE_TRANSMIT, vatin, invoiceUuid);
            }
            outboxService.enqueue(invoiceUuid, Topics.TDD_TRANSMIT, vatin, invoiceUuid);
        });

        log.info("Invoice prepared — {} (uuidV5 {}), transmissions scheduled", invoiceUuid, ctx.getInvoiceUuidV5());
        odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
    }

    // ── Helpers ───────────────────────────────────────────────────

    private boolean step(String name, Consumer<ProcessingContext> stage, ProcessingContext ctx) {
        try {
            stage.accept(ctx);
        } catch (Exception e) {
            log.error("Stage '{}' threw — invoice {}", name, ctx.getInvoice().getInvoiceUuid(), e);
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("PROCESSING_FAILED");
            ctx.setFailureReason(name + " error: " + e.getMessage());
        }
        return ctx.isShouldContinue();
    }

    /** Permanent pre-transmission failure — no retry, findings recorded, number released. */
    private void fail(String invoiceUuid, ProcessingContext ctx) {
        String fs = ctx.getFailureStatus();
        boolean dataProblem = "VALIDATION_FAILED".equals(fs) || "SCHEMATRON_FAILED".equals(fs);
        String reason = ctx.getFailureReason() != null ? ctx.getFailureReason() : "Unknown failure";

        // Official validation already stored its rule-level findings (PINT / TDD)
        if (!"SCHEMATRON_FAILED".equals(fs)) {
            lifecycle.replaceFindings(invoiceUuid,
                    dataProblem ? FindingEnums.Source.BUSINESS : FindingEnums.Source.SYSTEM,
                    toFindings(reason, fs));
        }

        lifecycle.transition(invoiceUuid,
                dataProblem ? InvoiceStatus.VALIDATION_FAILED : InvoiceStatus.FAILED,
                "pipeline", reason);
        lifecycle.releaseDuplicateGuard(invoiceUuid);   // nothing reached the network

        log.warn("Invoice {} stopped before transmission — {}: {}", invoiceUuid, fs, reason);
        odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
    }

    private List<InvoiceFinding> toFindings(String reason, String failureStatus) {
        List<InvoiceFinding> out = new ArrayList<>();
        for (String raw : reason.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("Business validation failed (")) continue;
            if (line.startsWith("- ") || line.startsWith("• ")) line = line.substring(2);
            Matcher m = RULE_ID.matcher(line);
            out.add(InvoiceFinding.builder()
                    .severity(FindingEnums.Severity.ERROR.name())
                    .ruleId(m.find() ? m.group(1) : failureStatus)
                    .message(line)
                    .build());
        }
        if (out.isEmpty()) {
            out.add(InvoiceFinding.builder()
                    .severity(FindingEnums.Severity.ERROR.name())
                    .ruleId(failureStatus).message(reason).build());
        }
        return out;
    }
    private void recordValidationFindings(String invoiceUuid, ProcessingContext ctx) {
        if (ctx.getPintFindings() != null) {
            lifecycle.replaceFindings(invoiceUuid, FindingEnums.Source.PINT, ctx.getPintFindings());
        }
        if (ctx.getTddFindings() != null) {
            lifecycle.replaceFindings(invoiceUuid, FindingEnums.Source.TDD, ctx.getTddFindings());
        }
    }
}