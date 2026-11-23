package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.domain.*;
import com.baramej.fawtara.domain.TransmissionEnums.*;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceFinding;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.repository.TransmissionRepository;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;

/**
 * SA §5.3.1 / §5.4.1 — "MLS not received within SLA":
 * retry the exchange with a new transmission; after mls-max-retries → FAILED.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MlsWatchdog {

    private final PeppolProperties props;
    private final TransmissionRepository transmissionRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceLifecycleService lifecycle;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final OdooWebhookService odooWebhookService;

    @Scheduled(fixedDelayString = "${fawtara.peppol.mls-watchdog-interval-ms:60000}", initialDelay = 30000)
    public void check() {
        if (!props.isMlsWatchdogEnabled()) return;
        List<Transmission> overdue = transmissionRepository.findOverdueMls(LocalDateTime.now());
        for (Transmission t : overdue) {
            try {
                handle(t);
            } catch (Exception e) {
                log.error("MLS watchdog failed for transmission {}", t.getTransmissionId(), e);
            }
        }
    }

    private void handle(Transmission t) {
        t.setStatus(TxStatus.MLS_TIMEOUT.name());
        t.setErrorDetail("No MLS within " + props.getMlsTimeoutMinutes() + " min");
        transmissionRepository.save(t);

        String uuid = t.getInvoiceUuid();
        if (uuid == null) return;
        Invoice inv = invoiceRepository.findByInvoiceUuid(uuid).orElse(null);
        if (inv == null) return;

        boolean isTdd = DocKind.TDD.name().equals(t.getDocKind());
        String tddType = isTdd ? (t.getTddType() == null ? "S" : t.getTddType()) : null;

        long timeouts = transmissionRepository.findByInvoiceUuidOrderByCreatedAtAsc(uuid).stream()
                .filter(x -> Direction.OUTBOUND.name().equals(x.getDirection()))
                .filter(x -> t.getDocKind().equals(x.getDocKind()))
                .filter(x -> !isTdd || tddType.equals(x.getTddType() == null ? "S" : x.getTddType()))
                .filter(x -> TxStatus.MLS_TIMEOUT.name().equals(x.getStatus()))
                .count();

        String what = isTdd ? "TDD(" + tddType + ")" : t.getDocKind();
        lifecycle.note(uuid, "MLS_OVERDUE", "watchdog",
                what + " transmission " + t.getTransmissionId() + " — no MLS (" + timeouts + "/" + props.getMlsMaxRetries() + ")");
        log.warn("MLS overdue — invoice {}, {} transmission {}, timeout #{}", uuid, what, t.getTransmissionId(), timeouts);

        if (timeouts >= props.getMlsMaxRetries()) {
            String msg = "No MLS received after " + timeouts + " transmission(s) of " + what;
            if (isTdd && "D".equals(tddType)) {
                lifecycle.note(uuid, "TDD_DISREGARD_UNCONFIRMED", "watchdog", msg);
            } else {
                lifecycle.replaceFindings(uuid, FindingEnums.Source.AS4, List.of(InvoiceFinding.builder()
                        .severity(FindingEnums.Severity.ERROR.name())
                        .ruleId(isTdd ? "TDD_MLS_TIMEOUT" : "MLS_TIMEOUT")
                        .message(msg).transmissionId(t.getTransmissionId()).build()));
                if (isTdd) lifecycle.updateTax(uuid, TaxStatus.FAILED, "watchdog", msg);
                else       lifecycle.updateDelivery(uuid, DeliveryStatus.FAILED, "watchdog", msg);
            }
        } else {
            // Reset outcome so the transmit guard allows a fresh send (new SBDH id)
            if (isTdd && !"D".equals(tddType)) lifecycle.updateTax(uuid, TaxStatus.PENDING, "watchdog", "retry after MLS timeout");
            if (!isTdd)                         lifecycle.updateDelivery(uuid, DeliveryStatus.PENDING, "watchdog", "retry after MLS timeout");

            String topic   = isTdd ? Topics.TDD_TRANSMIT : Topics.INVOICE_TRANSMIT;
            String payload = isTdd ? Topics.tddPayload(uuid, tddType) : uuid;
            transactionTemplate.executeWithoutResult(tx ->
                    outboxService.enqueue(uuid, topic, inv.getCompanyVatin(), payload));
        }
        odooWebhookService.pushStatusUpdate(uuid, null, null, null);
    }
}