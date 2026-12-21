package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.domain.InvoiceStatus;
import com.baramej.fawtara.domain.TransmissionEnums;
import com.baramej.fawtara.domain.TransmissionEnums.DocKind;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import com.baramej.fawtara.domain.TransmissionEnums.TddType;
/**
 * Kafka entry points. Non-blocking retries via retry topics
 * (<topic>-retry-N), final failures land in <topic>-dlt.
 * PermanentFailureException skips retries.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PipelineListeners {

    private final InvoicePrepareService prepareService;
    private final TransmissionService transmissionService;
    private final InvoiceLifecycleService lifecycle;
    private final OdooWebhookService odooWebhookService;
    private final PipelineGuard guard;


    // ── 1. Prepare ────────────────────────────────────────────────

    @RetryableTopic(
            attempts = "${fawtara.pipeline.prepare.attempts:4}",
            backoff = @Backoff(delayExpression = "${fawtara.pipeline.prepare.delay-ms:10000}",
                    multiplier = 3.0, maxDelay = 600_000),
            exclude = PermanentFailureException.class,
            kafkaTemplate = "kafkaTemplate",
            dltStrategy = DltStrategy.FAIL_ON_ERROR)

    @KafkaListener(topics = Topics.INVOICE_SUBMITTED,
            groupId = "fawtara-processor-group",
            containerFactory = "pipelineListenerFactory")

    public void onSubmitted(@Payload String invoiceUuid) throws Exception {
        prepareService.prepare(invoiceUuid.trim());
        // invoices.submitted → prepare
        if (guard.blocked(invoiceUuid, "prepare", false)) return;
    }

    // ── 2. Invoice → C3 ───────────────────────────────────────────
    @RetryableTopic(
            attempts = "${fawtara.pipeline.transmit.attempts:6}",
            backoff = @Backoff(delayExpression = "${fawtara.pipeline.transmit.delay-ms:30000}",
                    multiplier = 2.0, maxDelay = 900_000),
            exclude = PermanentFailureException.class,
            kafkaTemplate = "kafkaTemplate",
            dltStrategy = DltStrategy.FAIL_ON_ERROR)
    @KafkaListener(topics = Topics.INVOICE_TRANSMIT,
            groupId = "fawtara-transmit-invoice",
            containerFactory = "pipelineListenerFactory")
    public void onTransmitInvoice(@Payload String invoiceUuid) throws Exception {
        transmissionService.transmitInvoice(invoiceUuid.trim());
        // invoices.transmit.invoice → C3
        if (guard.blocked(invoiceUuid, "transmit", false)) return;
    }

    // ── 3. TDD → C5 ───────────────────────────────────────────────
    @RetryableTopic(
            attempts = "${fawtara.pipeline.transmit.attempts:6}",
            backoff = @Backoff(delayExpression = "${fawtara.pipeline.transmit.delay-ms:30000}",
                    multiplier = 2.0, maxDelay = 900_000),
            exclude = PermanentFailureException.class,
            kafkaTemplate = "kafkaTemplate",
            dltStrategy = DltStrategy.FAIL_ON_ERROR)
    @KafkaListener(topics = Topics.TDD_TRANSMIT,
            groupId = "fawtara-transmit-tdd",
            containerFactory = "pipelineListenerFactory")
    public void onTransmitTdd(@Payload String invoiceUuid) throws Exception {
        String[] p = invoiceUuid.trim().split("\\|");
        TddType type = p.length > 1 ? TddType.valueOf(p[1]) : TddType.S;
        transmissionService.transmitTdd(p[0], type);

    }

    // ── Dead letters (all three topics) ───────────────────────────
    @DltHandler
    public void onDeadLetter(@Payload String invoiceUuid,
                             @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
                             @Header(value = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String error) {
        String[] parts = invoiceUuid.trim().split("\\|");
        String uuid = parts[0];
        TransmissionEnums.TddType tddType = parts.length > 1 ? TransmissionEnums.TddType.valueOf(parts[1]) : TransmissionEnums.TddType.S;

        String detail = error != null ? error : "unknown error";
        log.error("DLT — topic {}, invoice {}: {}", topic, uuid, detail);
        try {
            if (topic.startsWith(Topics.INVOICE_TRANSMIT)) {
                transmissionService.markExhausted(uuid, DocKind.INVOICE, null, detail);
            } else if (topic.startsWith(Topics.TDD_TRANSMIT)) {
                transmissionService.markExhausted(uuid, DocKind.TDD, tddType, detail);
            } else {
                lifecycle.transition(uuid, InvoiceStatus.FAILED, "pipeline",
                        "Preparation failed after retries — " + detail);
                lifecycle.releaseDuplicateGuard(uuid);
                odooWebhookService.pushStatusUpdate(uuid, null, null, null);
            }
        } catch (Exception e) {
            log.error("DLT handling failed for invoice {} — needs manual attention", uuid, e);
        }
        // invoices.transmit.tdd ("uuid|S|R|D") → C5
        if (guard.blocked(invoiceUuid, "tdd", "D".equals(tddType))) return;
    }
}