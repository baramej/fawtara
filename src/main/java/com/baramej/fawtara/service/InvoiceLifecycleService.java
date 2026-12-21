package com.baramej.fawtara.service;

import com.baramej.fawtara.domain.*;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceEvent;
import com.baramej.fawtara.entity.InvoiceFinding;
import com.baramej.fawtara.repository.InvoiceEventRepository;
import com.baramej.fawtara.repository.InvoiceFindingRepository;
import com.baramej.fawtara.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Single owner of invoice status changes.
 * Every change is persisted in its own transaction (REQUIRES_NEW) and
 * logged to invoice_events, so a later failure never rolls status back.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceLifecycleService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceEventRepository eventRepository;
    private final InvoiceFindingRepository findingRepository;
    private final InvoiceStateMachine stateMachine;

    // ── Overall lifecycle ─────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Invoice transition(String invoiceUuid, InvoiceStatus to, String actor, String detail) {
        Invoice inv = load(invoiceUuid);
        String from = inv.getStatus();
        if (Objects.equals(from, to.name())) return inv;
        if (InvoiceStateMachine.isOperatorLocked(from) && !InvoiceStateMachine.isOperatorLocked(to.name())) {
            log.info("Invoice {} is {} — pipeline transition to {} ignored", invoiceUuid, from, to);
            return inv;
        }

        applyStatus(inv, to.name());
        if (InvoiceStatus.RELEASES_DUP_GUARD.contains(to)) inv.setDupGuard(false);
        if (to == InvoiceStatus.VALIDATION_FAILED || to == InvoiceStatus.FAILED) {
            inv.setErrorDetail(detail);
        }
        if (to == InvoiceStatus.COMPLETED) inv.setCompletedAt(LocalDateTime.now());
        invoiceRepository.save(inv);

        event(invoiceUuid, "STATUS", from, to.name(), actor, detail);
        log.info("Invoice {} status {} → {}", invoiceUuid, from, to);
        return inv;
    }

    /** Every pipeline status change goes through here: operator-owned statuses are never overwritten. */
    private void applyStatus(Invoice inv, String next) {
        String current = inv.getStatus();
        if (InvoiceStateMachine.isOperatorLocked(current) && !InvoiceStateMachine.isOperatorLocked(next)) {
            log.info("Invoice {} is {} — pipeline status {} not applied", inv.getInvoiceUuid(), current, next);
            return;
        }
        stateMachine.check(inv.getInvoiceUuid(), current, next);
        inv.setStatus(next);
    }

    // ── Delivery / tax outcomes (derive overall status) ───────────

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Invoice updateDelivery(String invoiceUuid, DeliveryStatus delivery, String actor, String detail) {
        Invoice inv = load(invoiceUuid);
        String from = inv.getDeliveryStatus();
        inv.setDeliveryStatus(delivery.name());
        if (inv.getTransmittedAt() == null
                && (delivery == DeliveryStatus.SENT || delivery == DeliveryStatus.AB || delivery == DeliveryStatus.AP)) {
            inv.setTransmittedAt(LocalDateTime.now());
        }
        event(invoiceUuid, "DELIVERY", from, delivery.name(), actor, detail);
        return deriveAndSave(inv, actor);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Invoice updateTax(String invoiceUuid, TaxStatus tax, String actor, String detail) {
        Invoice inv = load(invoiceUuid);
        String from = inv.getTaxStatus();
        if (inv.getTransmittedAt() == null
                && (tax == TaxStatus.TDD_SENT || tax == TaxStatus.AB || tax == TaxStatus.AP)) {
            inv.setTransmittedAt(LocalDateTime.now());   // TDD-only scenarios
        }
        event(invoiceUuid, "TAX", from, tax.name(), actor, detail);
        return deriveAndSave(inv, actor);
    }

    /**
     * Overall status once the invoice has left C2:
     *   any RE                         → ACTION_REQUIRED
     *   any FAILED                     → FAILED
     *   delivery positive & tax positive → COMPLETED
     *   otherwise                      → AWAITING_MLS
     */
    private Invoice deriveAndSave(Invoice inv, String actor) {
        DeliveryStatus d = DeliveryStatus.valueOf(inv.getDeliveryStatus());
        TaxStatus t = TaxStatus.valueOf(inv.getTaxStatus());

        InvoiceStatus overall;
        if (d == DeliveryStatus.RE || t == TaxStatus.RE)               overall = InvoiceStatus.ACTION_REQUIRED;
        else if (d == DeliveryStatus.FAILED || t == TaxStatus.FAILED)  overall = InvoiceStatus.FAILED;
        else if (d.isPositive() && t.isPositive())                     overall = InvoiceStatus.COMPLETED;
        else if (d == DeliveryStatus.PENDING && t == TaxStatus.PENDING) overall = InvoiceStatus.of(inv.getStatus());
        else                                                           overall = InvoiceStatus.AWAITING_MLS;

        String from = inv.getStatus();
        if (overall != null && !overall.name().equals(from)) {
            applyStatus(inv, overall.name());
            if (!overall.name().equals(inv.getStatus())) return invoiceRepository.save(inv);  // operator-owned status kept
            if (overall == InvoiceStatus.COMPLETED) inv.setCompletedAt(LocalDateTime.now());
            event(inv.getInvoiceUuid(), "STATUS", from, overall.name(), actor, "derived");
        }
        return invoiceRepository.save(inv);
    }

    // ── Findings ──────────────────────────────────────────────────

    /** Replace the active findings of one source with a new set. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void replaceFindings(String invoiceUuid, FindingEnums.Source source, List<InvoiceFinding> findings) {
        findingRepository.deactivate(invoiceUuid, source.name());
        for (InvoiceFinding f : findings) {
            f.setInvoiceUuid(invoiceUuid);
            f.setSource(source.name());
            if (f.getSeverity() == null) f.setSeverity(FindingEnums.Severity.ERROR.name());
            if (f.getMessage() == null) f.setMessage("(no message)");
            if (f.getLocation() != null && f.getLocation().length() > 1000) {
                f.setLocation(f.getLocation().substring(0, 1000));
            }
        }
        findingRepository.saveAll(findings);
    }

    // ── Events ────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void note(String invoiceUuid, String eventType, String actor, String detail) {
        event(invoiceUuid, eventType, null, null, actor, detail);
    }

    /** Release (seller, number, type, env) so the same number can be resubmitted. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseDuplicateGuard(String invoiceUuid) {
        invoiceRepository.lockByInvoiceUuid(invoiceUuid).ifPresent(inv -> {
            if (Boolean.TRUE.equals(inv.getDupGuard())) {
                inv.setDupGuard(false);
                invoiceRepository.save(inv);
                event(invoiceUuid, "DUP_GUARD_RELEASED", null, null, "system", null);
            }
        });
    }

    private void event(String uuid, String type, String from, String to, String actor, String detail) {
        eventRepository.save(InvoiceEvent.builder()
                .invoiceUuid(uuid).eventType(type)
                .fromStatus(from).toStatus(to)
                .actor(actor == null ? "system" : actor)
                .detail(detail)
                .build());
    }

    private Invoice load(String uuid) {
        return invoiceRepository.lockByInvoiceUuid(uuid)
                .orElseThrow(() -> new IllegalStateException("Invoice not found: " + uuid));
    }
}