package com.baramej.fawtara.service;

import com.baramej.fawtara.dto.InvoiceRequest;
import com.baramej.fawtara.dto.InvoiceResponse;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.repository.InvoiceLineRepository;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.service.InvoiceStateMachine.Action;
import com.baramej.fawtara.service.InvoiceStateMachine.Progress;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.BiFunction;

/** Operator actions on outbound invoices — validated by InvoiceStateMachine, audited in invoice_events. */
@Service
@RequiredArgsConstructor
@Slf4j
public class OperatorActionService {

    private static final Set<String> TECH_FAILED = Set.of("FAILED", "MLS_TIMEOUT");

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final InvoiceStateMachine stateMachine;
    private final InvoiceLifecycleService lifecycle;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final OdooWebhookService odooWebhook;
    private final InvoiceService invoiceService;

    public record Result(String invoiceUuid, String status, String deliveryStatus, String taxStatus,
                         Set<Action> allowedActions, String holdReason, String cancelReason,
                         String supersededBy, String message) {}

    // ══ Actions ═══════════════════════════════════════════════════

    public Result hold(String uuid, String reason, String actor) {
        return apply(uuid, Action.HOLD, actor, (inv, p) -> {
            inv.setHeldFromStatus(inv.getStatus());
            inv.setStatus("ON_HOLD");
            inv.setHoldReason(reason);
            inv.setHeldAt(LocalDateTime.now());
            inv.setHeldBy(actor);
            return "On hold" + (reason != null ? " — " + reason : "");
        });
    }

    public Result release(String uuid, String actor) {
        return apply(uuid, Action.RELEASE, actor, (inv, p) -> {
            inv.setHoldReason(null);
            inv.setHeldAt(null);
            inv.setHeldBy(null);
            if (inv.getInvoiceUuidV5() == null) {                  // never prepared
                inv.setStatus("QUEUED");
                enqueue(inv, Topics.INVOICE_SUBMITTED, inv.getInvoiceUuid());
                return "Released — re-queued for preparation";
            }
            inv.setStatus("TRANSMITTING");
            return "Released — " + requeuePending(inv, p, false);
        });
    }

    public Result cancel(String uuid, String reason, String actor) {
        return apply(uuid, Action.CANCEL, actor, (inv, p) -> {
            boolean disregard = p.needsDisregard();
            inv.setStatus("CANCELLED");
            inv.setCancelledAt(LocalDateTime.now());
            inv.setCancelReason(reason);
            inv.setDupGuard(false);                                // the number can be issued again
            if (disregard) enqueue(inv, Topics.TDD_TRANSMIT, inv.getInvoiceUuid() + "|D");
            return "Cancelled — " + reason + (disregard ? " — Disregard TDD queued" : "") + " — invoice number released";
        });
    }

    public Result retry(String uuid, String actor) {
        return apply(uuid, Action.RETRY, actor, (inv, p) -> {
            inv.setOperatorRetries((inv.getOperatorRetries() == null ? 0 : inv.getOperatorRetries()) + 1);
            inv.setErrorDetail(null);
            if (inv.getInvoiceUuidV5() == null) {
                inv.setStatus("QUEUED");
                enqueue(inv, Topics.INVOICE_SUBMITTED, inv.getInvoiceUuid());
                return "Re-queued for preparation";
            }
            inv.setStatus("TRANSMITTING");
            return "Retry — " + requeuePending(inv, p, true);
        });
    }

    public Result resubmitTdd(String uuid, String actor) {
        return apply(uuid, Action.RESUBMIT_TDD, actor, (inv, p) -> {
            inv.setTaxStatus("PENDING");
            inv.setStatus("TRANSMITTING");
            enqueue(inv, Topics.TDD_TRANSMIT, inv.getInvoiceUuid() + "|R");
            return "Resubmit (R) TDD queued";
        });
    }

    /**
     * Correct & resend: the corrected data becomes a NEW invoice under the same number;
     * the old one is SUPERSEDED (+ Disregard TDD if a TDD was accepted). Rolled back if the new one is refused.
     */
    public InvoiceResponse correctAndResend(String uuid, InvoiceRequest request, Client client,
                                            String source, String actor) {
        String[] prevStatus = new String[1];
        Boolean[] prevGuard = new Boolean[1];
        String[] prevEnv = new String[1];
        boolean[] disregard = new boolean[1];
        apply(uuid, Action.CORRECT_AND_RESEND, actor, (inv, p) -> {
            prevStatus[0] = inv.getStatus();
            prevGuard[0] = inv.getDupGuard();
            prevEnv[0] = inv.getEnvironment();
            disregard[0] = p.needsDisregard();
            inv.setStatus("SUPERSEDED");
            inv.setDupGuard(false);
            return "Superseded — corrected invoice being submitted";
        });

        InvoiceResponse resp;
        try {
            resp = invoiceService.acceptSync(request, client, source, prevEnv[0], null);
        } catch (RuntimeException e) {
            transactionTemplate.executeWithoutResult(tx -> invoiceRepository.lockByInvoiceUuid(uuid).ifPresent(inv -> {
                inv.setStatus(prevStatus[0]);
                inv.setDupGuard(prevGuard[0]);
                invoiceRepository.save(inv);
                lifecycle.note(uuid, "OP_CORRECT_AND_RESEND_ROLLBACK", actor, "Corrected invoice refused: " + e.getMessage());
            }));
            pushAfterCommit(uuid);
            throw e;
        }

        String newUuid = resp.getInvoiceUuid();
        transactionTemplate.executeWithoutResult(tx -> {
            invoiceRepository.lockByInvoiceUuid(uuid).ifPresent(old -> {
                old.setSupersededBy(newUuid);
                if (disregard[0]) enqueue(old, Topics.TDD_TRANSMIT, uuid + "|D");
                invoiceRepository.save(old);
            });
            invoiceRepository.lockByInvoiceUuid(newUuid).ifPresent(n -> {
                n.setPreviousInvoiceUuid(uuid);
                invoiceRepository.save(n);
            });
            lifecycle.note(uuid, "SUPERSEDED", actor, "Replaced by " + newUuid + (disregard[0] ? " — Disregard TDD queued" : ""));
            lifecycle.note(newUuid, "REPLACES", actor, "Corrected version of " + uuid);
        });
        pushAfterCommit(uuid);
        return resp;
    }

    public Map<String, Object> describe(String uuid) {
        Invoice inv = invoiceRepository.findByInvoiceUuid(uuid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        Map<Action, String> eval = stateMachine.evaluate(inv, stateMachine.progress(inv));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoiceUuid", uuid);
        out.put("status", inv.getStatus());
        out.put("deliveryStatus", inv.getDeliveryStatus());
        out.put("taxStatus", inv.getTaxStatus());
        out.put("allowedActions", eval.entrySet().stream().filter(e -> e.getValue() == null).map(e -> e.getKey().name()).toList());
        Map<String, String> blocked = new LinkedHashMap<>();
        eval.forEach((a, r) -> { if (r != null) blocked.put(a.name(), r); });
        out.put("blocked", blocked);
        return out;
    }

    // ══ Internals ═════════════════════════════════════════════════

    private Result apply(String uuid, Action action, String actor, BiFunction<Invoice, Progress, String> change) {
        String message = transactionTemplate.execute(tx -> {
            Invoice inv = invoiceRepository.lockByInvoiceUuid(uuid)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
            Progress p = stateMachine.progress(inv);
            String reason = stateMachine.evaluate(inv, p).get(action);
            if (reason != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, action + " not allowed: " + reason);
            }
            String from = inv.getStatus();
            String msg = change.apply(inv, p);
            invoiceRepository.save(inv);
            lifecycle.note(uuid, "OP_" + action, actor, from + " → " + inv.getStatus() + " — " + msg);
            return msg;
        });
        log.info("Operator {} on {} by {} — {}", action, uuid, actor, message);
        pushAfterCommit(uuid);
        Invoice inv = invoiceRepository.findByInvoiceUuid(uuid).orElseThrow();
        return new Result(uuid, inv.getStatus(), inv.getDeliveryStatus(), inv.getTaxStatus(),
                stateMachine.allowed(inv), inv.getHoldReason(), inv.getCancelReason(), inv.getSupersededBy(), message);
    }

    /** Re-queue only the legs that still need to go (Release) or that failed (Retry). */
    private String requeuePending(Invoice inv, Progress p, boolean failedOnly) {
        List<String> parts = new ArrayList<>();
        boolean c3Todo = p.c3Required() && (failedOnly ? TECH_FAILED.contains(inv.getDeliveryStatus()) : !p.c3Sent());
        boolean tddTodo = failedOnly ? TECH_FAILED.contains(inv.getTaxStatus()) : !p.tddSent();
        if (failedOnly && !c3Todo && !tddTodo) {                  // status FAILED without a leg status → finish what is missing
            c3Todo = p.c3Required() && !p.c3Sent();
            tddTodo = !p.tddSent();
        }
        if (c3Todo) {
            inv.setDeliveryStatus("PENDING");
            enqueue(inv, Topics.INVOICE_TRANSMIT, inv.getInvoiceUuid());
            parts.add("invoice → C3");
        }
        if (tddTodo) {
            inv.setTaxStatus("PENDING");
            String type = p.tddSent() && p.tddMls() != null ? "R" : "S";
            enqueue(inv, Topics.TDD_TRANSMIT, inv.getInvoiceUuid() + "|" + type);
            parts.add("TDD " + type + " → C5");
        }
        return parts.isEmpty() ? "nothing pending" : String.join(" + ", parts) + " queued";
    }

    private void enqueue(Invoice inv, String topic, String payload) {
        outboxService.enqueue(inv.getInvoiceUuid(), topic,
                inv.getCompanyVatin() != null ? inv.getCompanyVatin() : "unknown", payload);
    }

    private void pushAfterCommit(String uuid) {
        try {
            invoiceRepository.findByInvoiceUuid(uuid).ifPresent(inv ->
                    odooWebhook.pushInvoice(inv, invoiceLineRepository.findByInvoiceUuidOrderByLineIdAsc(uuid)));
        } catch (Exception e) {
            log.warn("Odoo push after operator action failed for {}: {}", uuid, e.getMessage());
        }
    }
}