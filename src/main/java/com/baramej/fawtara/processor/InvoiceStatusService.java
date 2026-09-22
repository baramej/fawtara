package com.baramej.fawtara.processor;

import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceStatusService {

    private final InvoiceRepository invoiceRepository;
    private final OdooWebhookService odooWebhookService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailureStatus(String invoiceUuid,
                                  String status,
                                  String errorDetail) {
        invoiceRepository.findByInvoiceUuid(invoiceUuid).ifPresent(inv -> {
            inv.setStatus(status);
            inv.setErrorDetail(errorDetail);
            invoiceRepository.save(inv);
        });

        log.info("Failure status persisted — uuid: {}, status: {}",
                invoiceUuid, status);

        // Push to Odoo after DB commit
        odooWebhookService.pushStatusUpdate(
                invoiceUuid, status, errorDetail, null);
    }
}