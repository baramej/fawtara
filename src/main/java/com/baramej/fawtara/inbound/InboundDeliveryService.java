package com.baramej.fawtara.inbound;

import com.baramej.fawtara.config.InboundDeliveryProperties;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * Delivery of a VALIDATED received document to C4.
 * States: VALIDATED → (DELIVERING …) → DELIVERED. Confirmed delivery ⇒ MLS AP, otherwise AB.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InboundDeliveryService {

    private final ReceivedDocumentRepository receivedRepository;
    private final ClientRepository clientRepository;
    private final ReceivedPushService push;
    private final InvoiceLifecycleService lifecycle;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final InboundDeliveryProperties props;

    /**
     * One delivery attempt.
     * @param resume true when called outside InboundProcessor (watchdog) → re-enqueue processing for MLS + TDD
     */
    public void attempt(String receivedUuid, boolean resume) {
        ReceivedDocument d = receivedRepository.findByReceivedUuid(receivedUuid).orElse(null);
        if (d == null || !("VALIDATED".equals(d.getStatus()) || "DELIVERING".equals(d.getStatus()))) return;

        Client c = d.getClientId() == null ? null : clientRepository.findByClientId(d.getClientId()).orElse(null);
        String mode = ReceivedPushService.mode(c);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime deadline = d.getDeliveryDeadline() != null ? d.getDeliveryDeadline()
                : now.plusMinutes("API".equals(mode) ? props.getPullConfirmMinutes() : props.getConfirmWaitMinutes());

        // Unknown receiver accepted (Testbed) or pull mode
        if (c == null || "API".equals(mode)) {
            if (!now.isBefore(deadline)) markDelivered(receivedUuid, "API", false, null, resume);
            else park(receivedUuid, d.getDeliveryAttempts(), deadline, deadline, null);
            return;
        }

        ReceivedPushService.Ack ack = push.deliver(d, c);
        int attempts = d.getDeliveryAttempts() + 1;
        if (ack.delivered()) {
            markDelivered(receivedUuid, mode, ack.confirmed(), ack.ref(), resume);
            return;
        }
        log.warn("Inbound {} — {} push attempt {} failed: {}", receivedUuid, mode, attempts, ack.error());
        if (!now.isBefore(deadline)) {
            lifecycle.note(receivedUuid, "DELIVERY_FALLBACK", "pipeline",
                    mode + " push failed " + attempts + "x (" + ack.error() + ") — available via API, MLS AB");
            park(receivedUuid, attempts, null, deadline, ack.error());
            markDelivered(receivedUuid, "API", false, null, resume);
            return;
        }
        int[] r = props.getRetrySeconds();
        int delay = r[Math.min(attempts - 1, r.length - 1)];
        park(receivedUuid, attempts, now.plusSeconds(delay), deadline, ack.error());
    }

    /** POST /received/{id}/ack — the client's system confirms it has the document. */
    public ReceivedDocument confirm(String receivedUuid, String ref) {
        markDelivered(receivedUuid, "API", true, ref, true);
        return receivedRepository.findByReceivedUuid(receivedUuid).orElseThrow();
    }

    /** @return true if this call moved the document to DELIVERED */
    public boolean markDelivered(String receivedUuid, String channel, boolean confirmed, String ref, boolean resume) {
        Boolean changed = transactionTemplate.execute(tx -> {
            ReceivedDocument x = receivedRepository.lockByReceivedUuid(receivedUuid).orElse(null);
            if (x == null) return false;
            LocalDateTime now = LocalDateTime.now();
            if ("DELIVERED".equals(x.getStatus())) {
                // late confirmation (MLS may already be AB) — record it, no second MLS
                if (confirmed && x.getDeliveryConfirmedAt() == null) {
                    x.setDeliveryConfirmedAt(now);
                    if (ref != null) x.setDeliveryRef(ref);
                    receivedRepository.save(x);
                    lifecycle.note(receivedUuid, "DELIVERY_CONFIRMED", "client",
                            "Confirmed after delivery" + (ref != null ? " — ref " + ref : ""));
                }
                return false;
            }
            if (!"VALIDATED".equals(x.getStatus()) && !"DELIVERING".equals(x.getStatus())) return false;

            x.setStatus("DELIVERED");
            x.setDeliveryChannel(channel);
            x.setDeliveredAt(now);
            x.setNextDeliveryAt(null);
            if (confirmed) x.setDeliveryConfirmedAt(now);
            if (ref != null) x.setDeliveryRef(ref);
            receivedRepository.save(x);
            lifecycle.note(receivedUuid, "DELIVERED", confirmed ? "client" : "pipeline",
                    "Channel " + channel + (confirmed ? " — confirmed" : " — not confirmed")
                            + (ref != null ? ", ref " + ref : ""));
            if (resume) {
                outboxService.enqueue(receivedUuid, Topics.INBOUND_RECEIVED,
                        x.getReceiverValue() != null ? x.getReceiverValue() : "unknown", receivedUuid);
            }
            return true;
        });
        return Boolean.TRUE.equals(changed);
    }

    private void park(String receivedUuid, int attempts, LocalDateTime next, LocalDateTime deadline, String error) {
        transactionTemplate.executeWithoutResult(tx -> receivedRepository.lockByReceivedUuid(receivedUuid).ifPresent(x -> {
            if (!"VALIDATED".equals(x.getStatus()) && !"DELIVERING".equals(x.getStatus())) return; // ack won the race
            x.setStatus("DELIVERING");
            x.setDeliveryAttempts(attempts);
            x.setNextDeliveryAt(next);
            x.setDeliveryDeadline(deadline);
            if (error != null) x.setLastPushError(error);
            receivedRepository.save(x);
        }));
    }

    /** Retries pushes and finalizes pull-mode waits. */
    @Scheduled(fixedDelayString = "${fawtara.inbound.watchdog-ms:30000}", initialDelay = 20_000)
    public void watchdog() {
        for (ReceivedDocument d : receivedRepository
                .findTop50ByStatusAndNextDeliveryAtBeforeOrderByNextDeliveryAtAsc("DELIVERING", LocalDateTime.now())) {
            try {
                attempt(d.getReceivedUuid(), true);
            } catch (Exception e) {
                log.warn("Delivery watchdog — {} failed: {}", d.getReceivedUuid(), e.getMessage());
            }
        }
    }
}