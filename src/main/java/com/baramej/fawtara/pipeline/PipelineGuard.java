package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Pipeline listeners ask this before doing work: held / cancelled / superseded invoices are skipped. */
@Component
@RequiredArgsConstructor
@Slf4j
public class PipelineGuard {

    private final InvoiceRepository invoiceRepository;

    /** @param disregard true for a Disregard (D) TDD — still allowed for CANCELLED / SUPERSEDED */
    public boolean blocked(String invoiceUuid, String stage, boolean disregard) {
        String status = invoiceRepository.findByInvoiceUuid(invoiceUuid).map(Invoice::getStatus).orElse(null);
        if ("ON_HOLD".equals(status)
                || (!disregard && ("CANCELLED".equals(status) || "SUPERSEDED".equals(status)))) {
            log.info("Pipeline {} skipped — invoice {} is {}", stage, invoiceUuid, status);
            return true;
        }
        return false;
    }
}