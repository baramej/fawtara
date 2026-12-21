package com.baramej.fawtara.service;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.repository.TransmissionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.Predicate;

/**
 * Single source of truth for (1) legal status transitions and (2) which operator actions
 * are allowed right now — derived from the invoice + its transmissions (SA §5.6, §8).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class InvoiceStateMachine {

    public enum Action { HOLD, RELEASE, CANCEL, RETRY, RESUBMIT_TDD, CORRECT_AND_RESEND }

    /** Statuses owned by an operator — the pipeline must never overwrite them. */
    public static final Set<String> OPERATOR_LOCKED = Set.of("ON_HOLD", "CANCELLED", "SUPERSEDED");
    private static final Set<String> TERMINAL = Set.of("CANCELLED", "SUPERSEDED");
    private static final Set<String> IN_PROGRESS = Set.of("QUEUED", "PROCESSING", "TRANSMITTING", "AWAITING_MLS");
    private static final Set<String> POSITIVE = Set.of("AB", "AP");
    private static final Set<String> TECH_FAILED = Set.of("FAILED", "MLS_TIMEOUT");

    private static final Map<String, Set<String>> TRANSITIONS = Map.ofEntries(
            Map.entry("QUEUED", Set.of("PROCESSING", "VALIDATION_FAILED", "FAILED", "ON_HOLD", "CANCELLED")),
            Map.entry("PROCESSING", Set.of("QUEUED", "TRANSMITTING", "AWAITING_MLS", "COMPLETED", "VALIDATION_FAILED",
                    "ACTION_REQUIRED", "FAILED")),
            Map.entry("TRANSMITTING", Set.of("AWAITING_MLS", "COMPLETED", "ACTION_REQUIRED", "FAILED", "ON_HOLD", "CANCELLED")),
            Map.entry("AWAITING_MLS", Set.of("TRANSMITTING", "COMPLETED", "ACTION_REQUIRED", "FAILED", "CANCELLED")),
            Map.entry("ACTION_REQUIRED", Set.of("TRANSMITTING", "AWAITING_MLS", "COMPLETED", "FAILED", "CANCELLED", "SUPERSEDED")),
            Map.entry("FAILED", Set.of("QUEUED", "TRANSMITTING", "AWAITING_MLS", "COMPLETED", "ACTION_REQUIRED",
                    "CANCELLED", "SUPERSEDED")),
            Map.entry("VALIDATION_FAILED", Set.of("CANCELLED", "SUPERSEDED")),
            Map.entry("COMPLETED", Set.of("TRANSMITTING", "AWAITING_MLS", "ACTION_REQUIRED")),   // TDD R after a late C5 RE
            Map.entry("ON_HOLD", Set.of("QUEUED", "TRANSMITTING", "CANCELLED")),
            Map.entry("CANCELLED", Set.of()),
            Map.entry("SUPERSEDED", Set.of()));

    private final TransmissionRepository transmissionRepository;

    @Value("${fawtara.state-machine.enforce:false}")
    private boolean enforce;

    /** What has actually left the building — from the transmissions table, not from status. */
    public record Progress(boolean c3Required, boolean c3Sent, String c3Mls,
                           boolean tddSent, String tddMls, boolean disregardSent) {
        public boolean anySent() { return c3Sent || tddSent || disregardSent; }
        /** A submitted TDD that C5 did not reject and that was not yet disregarded */
        public boolean needsDisregard() { return tddSent && !disregardSent && !"RE".equals(tddMls); }
    }

    public static boolean isOperatorLocked(String status) {
        return status != null && OPERATOR_LOCKED.contains(status);
    }

    /** Observe mode logs illegal transitions; enforce mode throws. Unknown statuses are let through. */
    public void check(String invoiceUuid, String from, String to) {
        if (from == null || to == null || from.equals(to)) return;
        Set<String> allowed = TRANSITIONS.get(from);
        if (allowed == null || allowed.contains(to)) return;
        String msg = "Illegal status transition " + from + " → " + to + " for invoice " + invoiceUuid;
        if (enforce) throw new IllegalStateException(msg);
        log.warn("[state-machine] {}", msg);
    }

    public Progress progress(Invoice inv) {
        List<Transmission> txs = transmissionRepository.findByInvoiceUuid(inv.getInvoiceUuid());
        Transmission lastInvoice = latest(txs, t -> outbound(t) && !"TDD".equals(t.getDocKind()) && !"MLS".equals(t.getDocKind()));
        Transmission lastTdd = latest(txs, t -> outbound(t) && "TDD".equals(t.getDocKind()) && !"D".equals(t.getTddType()));
        boolean disregard = txs.stream().anyMatch(t -> outbound(t) && "TDD".equals(t.getDocKind())
                && "D".equals(t.getTddType()) && t.getSentAt() != null);
        return new Progress(c3Required(inv),
                lastInvoice != null && lastInvoice.getSentAt() != null, lastInvoice == null ? null : lastInvoice.getMlsCode(),
                lastTdd != null && lastTdd.getSentAt() != null, lastTdd == null ? null : lastTdd.getMlsCode(),
                disregard);
    }

    /** null value = allowed; otherwise the reason it is not. */
    public Map<Action, String> evaluate(Invoice inv, Progress p) {
        String s = inv.getStatus();
        String delivery = inv.getDeliveryStatus();
        String tax = inv.getTaxStatus();
        boolean terminal = TERMINAL.contains(s);
        boolean held = "ON_HOLD".equals(s);
        String locked = terminal || held ? "Invoice is " + s : null;
        boolean delivered = p.c3Sent() && !"RE".equals(p.c3Mls());                       // at / on its way to the buyer's AP
        boolean reportedOnly = !p.c3Required() && p.tddSent() && POSITIVE.contains(p.tddMls());
        String creditNote = " — issue a credit note (381) instead";

        Map<Action, String> m = new EnumMap<>(Action.class);
        m.put(Action.HOLD, locked != null ? locked
                : p.anySent() ? "Already transmitted — hold is only possible before anything is sent"
                : !Set.of("QUEUED", "TRANSMITTING").contains(s) ? "Hold is only possible while queued or waiting to transmit"
                : null);
        m.put(Action.RELEASE, held ? null : "Invoice is not on hold");
        m.put(Action.CANCEL, terminal ? locked
                : delivered ? "Delivered to the buyer's access point" + creditNote
                : reportedOnly ? "Already accepted by the Tax Authority" + creditNote
                : null);
        boolean techFailure = "FAILED".equals(s) || TECH_FAILED.contains(delivery) || TECH_FAILED.contains(tax);
        m.put(Action.RETRY, locked != null ? locked : techFailure ? null : "Nothing to retry");
        m.put(Action.RESUBMIT_TDD, locked != null ? locked : "RE".equals(tax) ? null : "The Tax Authority has not rejected the TDD");
        m.put(Action.CORRECT_AND_RESEND, locked != null ? locked
                : IN_PROGRESS.contains(s) ? "Invoice is still being processed"
                : delivered ? "Delivered to the buyer" + creditNote
                : reportedOnly || "COMPLETED".equals(s) ? "Already accepted by the Tax Authority" + creditNote
                : null);
        return m;
    }

    public Set<Action> allowed(Invoice inv) {
        Map<Action, String> m = evaluate(inv, progress(inv));
        Set<Action> r = EnumSet.noneOf(Action.class);
        m.forEach((a, reason) -> { if (reason == null) r.add(a); });
        return r;
    }

    /** Receiver is a real Peppol participant (not a 0248:99777000009x substitute) → invoice goes to C3. */
    static boolean c3Required(Invoice inv) {
        String r = inv.getReceiverParticipantId();
        if (r == null || r.isBlank()) return false;
        String v = r.contains(":") ? r.substring(r.lastIndexOf(':') + 1) : r;
        return !v.startsWith("99777");
    }

    private static boolean outbound(Transmission t) { return "OUTBOUND".equals(t.getDirection()); }

    private static Transmission latest(List<Transmission> txs, Predicate<Transmission> f) {
        return txs.stream().filter(f)
                .max(Comparator.comparing(Transmission::getSentAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
    }
}