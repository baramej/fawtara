package com.baramej.fawtara.processor;

import com.baramej.fawtara.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles persisting failure status in its own independent transaction.
 *
 * This MUST live in a separate bean from InvoiceProcessorService.
 * Spring's @Transactional relies on proxies — a method calling another
 * method on "this" within the same class bypasses the proxy entirely,
 * silently ignoring propagation = REQUIRES_NEW. Calling this through
 * a distinct bean reference (injected here) goes through the proxy
 * correctly, so the new transaction actually takes effect and commits
 * independently of the caller's (soon-to-rollback) transaction.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceStatusService {

    private final InvoiceRepository invoiceRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailureStatus(String invoiceUuid, String status, String errorDetail) {
        invoiceRepository.findByInvoiceUuid(invoiceUuid).ifPresent(inv -> {
            inv.setStatus(status);
            inv.setErrorDetail(errorDetail);
            invoiceRepository.save(inv);
        });
        log.info("Failure status persisted independently — uuid: {}, status: {}",
                invoiceUuid, status);
    }
}