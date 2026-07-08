package com.baramej.fawtara.notification;

import com.baramej.fawtara.config.OdooProperties;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Notification Service.
 *
 * Consumes invoices.processed and pushes cleared invoice
 * data to Odoo via JSON-RPC.
 *
 * If Odoo is down, Kafka offset is not committed and the
 * event will be retried when Odoo comes back up.
 * The processor is completely unaffected.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationService {

    private final InvoiceRepository invoiceRepository;
    private final OdooClient odooClient;
    private final OdooProperties odooProperties;

    @KafkaListener(
            topics = "invoices.processed",
            groupId = "fawtara-notification-group",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void onInvoiceCleared(
            ConsumerRecord<String, String> record,
            Acknowledgment acknowledgment) {

        String invoiceUuid = record.value();
        String tenantVatin = record.key();

        log.info("Notification received — uuid: {}, tenant: {}",
                invoiceUuid, tenantVatin);

        try {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElse(null);

            if (invoice == null) {
                log.warn("Invoice not found — uuid: {}", invoiceUuid);
                acknowledgment.acknowledge();
                return;
            }

            // Push to Odoo if enabled
            if (odooProperties.isEnabled()) {
                pushToOdoo(invoice);
            }

            acknowledgment.acknowledge();
            log.info("Notification complete — uuid: {}", invoiceUuid);

        } catch (Exception e) {
            log.error("Notification failed — uuid: {}, error: {}",
                    invoiceUuid, e.getMessage(), e);
            // Do not acknowledge — Kafka retries
        }
    }

    /**
     * Push invoice data to Odoo via fawtara.invoice.upsert_from_fawtara
     */
    private void pushToOdoo(Invoice invoice) throws Exception {

        Map<String, Object> vals = new HashMap<>();

        // Identifiers
        vals.put("invoice_uuid", invoice.getInvoiceUuid());
        vals.put("invoice_uuid_v5", invoice.getInvoiceUuidV5());
        vals.put("invoice_number", invoice.getInvoiceNumber());
        vals.put("clearance_id", invoice.getClearanceId());
        vals.put("company_vatin", invoice.getCompanyVatin());

        // Status
        vals.put("status", invoice.getStatus());
        vals.put("invoice_type_code", invoice.getInvoiceTypeCode());
        vals.put("transaction_type", invoice.getTransactionType());
        vals.put("currency_code", invoice.getCurrencyCode());

        // Dates
        if (invoice.getIssueDate() != null) {
            vals.put("issue_date",
                    invoice.getIssueDate().toString());
        }
        if (invoice.getCreatedAt() != null) {
            vals.put("received_at",
                    invoice.getCreatedAt()
                            .format(DateTimeFormatter
                                    .ofPattern("yyyy-MM-dd HH:mm:ss")));
        }
        if (invoice.getStatus().equals("CLEARED")) {
            vals.put("cleared_at",
                    java.time.LocalDateTime.now()
                            .format(DateTimeFormatter
                                    .ofPattern("yyyy-MM-dd HH:mm:ss")));
        }

        // Seller
        vals.put("seller_name", invoice.getSellerName());
        vals.put("seller_vatin", invoice.getSellerVatin());
        vals.put("seller_city", invoice.getSellerCity());
        vals.put("seller_country_code", invoice.getSellerCountryCode());
        vals.put("seller_contact_email", invoice.getSellerContactEmail());
        vals.put("seller_contact_phone", invoice.getSellerContactPhone());

        // Buyer
        vals.put("buyer_name", invoice.getBuyerName());
        vals.put("buyer_vatin", invoice.getBuyerVatin());
        vals.put("buyer_city", invoice.getBuyerCity());
        vals.put("buyer_country_code", invoice.getBuyerCountryCode());

        // Amounts
        if (invoice.getTotalAmountWithoutTax() != null) {
            vals.put("total_amount_without_tax",
                    invoice.getTotalAmountWithoutTax().doubleValue());
        }
        if (invoice.getTotalTaxAmount() != null) {
            vals.put("total_tax_amount",
                    invoice.getTotalTaxAmount().doubleValue());
        }
        if (invoice.getTotalAmountWithTax() != null) {
            vals.put("total_amount_with_tax",
                    invoice.getTotalAmountWithTax().doubleValue());
        }
        if (invoice.getAmountDueForPayment() != null) {
            vals.put("amount_due_for_payment",
                    invoice.getAmountDueForPayment().doubleValue());
        }

        // Storage
        vals.put("minio_xml_key", invoice.getMinioXmlKey());
        vals.put("minio_qr_key", invoice.getMinioQrKey());

        // Notes
        vals.put("invoice_note", invoice.getInvoiceNote());
        vals.put("contract_reference", invoice.getContractReference());
        vals.put("error_detail", invoice.getErrorDetail());

        // Call Odoo upsert method
        Object result = odooClient.callMethod(
                "fawtara.invoice",
                "upsert_from_fawtara",
                List.of(vals),
                Map.of());

        log.info("Pushed to Odoo — uuid: {}, odoo_id: {}",
                invoice.getInvoiceUuid(), result);
    }
}