package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.domain.RoutingScenario;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.peppol.ParticipantLookupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import static com.baramej.fawtara.domain.RoutingScenario.*;

/** Decides receiver participant + whether the invoice goes to a C3 (SA Table 3). */
@Service
@RequiredArgsConstructor
@Slf4j
public class RoutingService {

    private final PeppolProperties props;
    private final ParticipantLookupService lookup;

    public record RoutingDecision(RoutingScenario scenario, String receiverParticipantId,
                                  boolean sendToC3, String reason) {}

    public RoutingDecision decide(Invoice inv) {
        RoutingDecision d = decideInternal(inv);
        // Testbed option: push TDD-only scenarios to the Testbed C3 as well
        if (props.isUseTestbed() && props.isTestbedForceC3() && !d.sendToC3()) {
            d = new RoutingDecision(d.scenario(), d.receiverParticipantId(), true, d.reason() + " (testbed-force-c3)");
        }
        log.info("Routing — invoice {}: {} → {} (C3: {}) — {}", inv.getInvoiceUuid(),
                d.scenario(), d.receiverParticipantId(), d.sendToC3(), d.reason());
        return d;
    }

    private RoutingDecision decideInternal(Invoice inv) {
        if ("B2C".equals(inv.getTransactionType())) {
            return new RoutingDecision(B2C, SUB_B2C, false, "B2C — TDD only");
        }
        if (Boolean.TRUE.equals(inv.getDeemedSupplyNotShared())) {
            return new RoutingDecision(DEEMED_SUPPLY, SUB_DEEMED, false, "Deemed supply, not shared — TDD only");
        }

        boolean foreign = inv.getBuyerCountryCode() != null && !"OM".equalsIgnoreCase(inv.getBuyerCountryCode());
        if (foreign) {
            String explicit = inv.getBuyerParticipantId();
            if (explicit != null && !explicit.isBlank()) {
                if (props.isMockClearance()
                        || lookup.lookup(explicit) == ParticipantLookupService.Result.REGISTERED) {
                    return new RoutingDecision(EXPORT_PEPPOL, explicit, true, "Foreign buyer on Peppol");
                }
                return new RoutingDecision(EXPORT_NON_PEPPOL, SUB_EXPORT, false,
                        "Foreign buyer " + explicit + " not on Peppol — TDD only");
            }
            return new RoutingDecision(EXPORT_NON_PEPPOL, SUB_EXPORT, false, "Export, no buyer Peppol ID — TDD only");
        }

        String buyerPid = "0248:" + inv.getBuyerVatin();

        if (props.isUseTestbed()) {
            return new RoutingDecision(TESTBED_C3, buyerPid, true, "Testbed — fixed C3 receiver");
        }
        if (props.isMockClearance() || !props.isSmpLookupEnabled()) {
            return new RoutingDecision(DOMESTIC_PEPPOL, buyerPid, true,
                    props.isMockClearance() ? "Mock network — lookup skipped" : "SMP lookup disabled");
        }
        if (lookup.lookup(buyerPid) == ParticipantLookupService.Result.REGISTERED) {
            return new RoutingDecision(DOMESTIC_PEPPOL, buyerPid, true, "Buyer registered on Oman SMP");
        }
        return new RoutingDecision(NON_PEPPOL_BUYER, SUB_NON_PEPPOL, false,
                "Buyer " + buyerPid + " not on Oman SMP (partial roll-out) — TDD only");
    }
}