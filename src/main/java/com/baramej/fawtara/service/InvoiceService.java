package com.baramej.fawtara.service;

import com.baramej.fawtara.dto.*;
import com.baramej.fawtara.entity.*;
import com.baramej.fawtara.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final InvoiceVatBreakdownRepository vatBreakdownRepository;
    private final InvoiceCalculationService calculationService;
    private final KafkaTemplate<String, String> kafkaTemplate;

    /**
     * Accept an invoice from C1.
     * Saves to PostgreSQL and publishes to Kafka.
     * Returns UUID immediately without waiting for processing.
     */
    @Transactional
    public Mono<InvoiceResponse> accept(InvoiceRequest request) {

        return Mono.fromCallable(() -> {

            // 1. Generate internal tracking UUID
            String invoiceUuid = UUID.randomUUID().toString();


            log.info("Invoice received — number: {}, type: {}, seller: {}, uuid: {}",
                    request.getInvoiceNumber(),
                    request.getInvoiceTypeCode(),
                    request.getSellerVatin(),
                    invoiceUuid);

            // 2. Handle B2C defaults
            //    If buyer is a consumer, C2 fills fixed values
            String buyerName = request.getBuyerName();
            String buyerVatin = request.getBuyerVatin();
            String buyerCountryCode = null;

            if ("B2C".equals(request.getTransactionType())) {
                if (buyerName == null || buyerName.isBlank()) {
                    buyerName = "General customer"; // IBT-044 B2C fixed
                }
                if (buyerVatin == null || buyerVatin.isBlank()) {
                    buyerVatin = "997770000099"; // IBT-049 B2C dummy PID
                }
                buyerCountryCode = "OM"; // IBT-055 B2C fixed
            } else {
                buyerCountryCode = request.getBuyerAddress() != null
                        ? request.getBuyerAddress().getCountryCode()
                        : null;
            }

            String sellerUuid = null;
            if ("B2C".equals(request.getTransactionType())) {
                sellerUuid = request.getSellerUuid();
                if (sellerUuid == null || sellerUuid.isBlank()) {
                    sellerUuid = generateSellerUuid(request.getSellerVatin());
                }
            }

            // 3. Build line entities and calculate totals
            List<InvoiceLine> lines = calculationService
                    .buildLines(invoiceUuid, request.getLines());

            List<InvoiceVatBreakdown> vatBreakdown = calculationService
                    .buildVatBreakdown(invoiceUuid, lines);

            Map<String, BigDecimal> totals = calculationService
                    .calculateTotals(lines, vatBreakdown);

            // 4. Build and save the Invoice entity
            Invoice invoice = Invoice.builder()
                    .invoiceUuid(invoiceUuid)
                    .invoiceNumber(request.getInvoiceNumber())
                    .companyVatin(request.getSellerVatin())
                    .invoiceTypeCode(request.getInvoiceTypeCode())
                    .transactionType(request.getTransactionType())
                    .issueDate(LocalDate.parse(request.getIssueDate()))
                    .issueTime(request.getIssueTime())
                    .currencyCode(request.getCurrencyCode() != null
                            ? request.getCurrencyCode() : "OMR")
                    .taxAccountingCurrency(request.getTaxAccountingCurrency())
                    .paymentDueDate(request.getPaymentDueDate() != null
                            ? LocalDate.parse(request.getPaymentDueDate()) : null)
                    .buyerReference(request.getBuyerReference())
                    .projectReference(request.getProjectReference())
                    .contractReference(request.getContractReference())
                    .purchaseOrderRef(request.getPurchaseOrderReference())
                    .invoiceNote(request.getInvoiceNote())
                    // Seller
                    .sellerName(request.getSellerName())
                    .sellerTradingName(request.getSellerTradingName())
                    .sellerVatin(request.getSellerVatin())
                    .sellerTin(request.getSellerTin())
                    .sellerAddressLine1(request.getSellerAddress().getAddressLine1())
                    .sellerAddressLine2(request.getSellerAddress().getAddressLine2())
                    .sellerAddressLine3(request.getSellerAddress().getAddressLine3())
                    .sellerCity(request.getSellerAddress().getCity())
                    .sellerPostCode(request.getSellerAddress().getPostCode())
                    .sellerCountryCode(request.getSellerAddress().getCountryCode())
                    .sellerContactName(request.getSellerContactName())
                    .sellerContactPhone(request.getSellerContactPhone())
                    .sellerContactEmail(request.getSellerContactEmail())
                    .sellerUuid(sellerUuid)
                    // Buyer
                    .buyerName(buyerName)
                    .buyerVatin(buyerVatin)
                    .buyerTrn(request.getBuyerTrn())
                    .buyerCountryCode(buyerCountryCode)
                    .buyerCity(request.getBuyerAddress() != null
                            ? request.getBuyerAddress().getCity() : null)
                    .buyerPostCode(request.getBuyerAddress() != null
                            ? request.getBuyerAddress().getPostCode() : null)
                    .buyerAddressLine1(request.getBuyerAddress() != null
                            ? request.getBuyerAddress().getAddressLine1() : null)
                    .buyerAddressLine2(request.getBuyerAddress() != null
                            ? request.getBuyerAddress().getAddressLine2() : null)
                    .buyerAddressLine3(request.getBuyerAddress() != null
                            ? request.getBuyerAddress().getAddressLine3() : null)
                    .buyerContactName(request.getBuyerContactName())
                    .buyerContactPhone(request.getBuyerContactPhone())
                    .buyerContactEmail(request.getBuyerContactEmail())
                    // Preceding invoice (credit notes)
                    .precedingInvoiceNumber(request.getPrecedingInvoice() != null
                            ? request.getPrecedingInvoice().getPrecedingInvoiceNumber() : null)
                    .precedingInvoiceUuid(request.getPrecedingInvoice() != null
                            ? request.getPrecedingInvoice().getPrecedingInvoiceUuid() : null)
                    .precedingReasonCode(request.getPrecedingInvoice() != null
                            ? request.getPrecedingInvoice().getCreditNoteReasonCode() : null)
                    .precedingInvoiceDate(request.getPrecedingInvoice() != null
                            && request.getPrecedingInvoice().getPrecedingInvoiceDate() != null
                            ? LocalDate.parse(request.getPrecedingInvoice().getPrecedingInvoiceDate()) : null)
                    // Delivery
                    .actualDeliveryDate(request.getActualDeliveryDate() != null
                            ? LocalDate.parse(request.getActualDeliveryDate()) : null)
                    .deliverToPartyName(request.getDeliverToPartyName())
                    // Oman specific
                    .customsDeclarationNumber(request.getCustomsDeclarationNumber())
                    .incoterms(request.getIncoterms())
                    // Payment
                    .paymentMeansCode(request.getPaymentMeans() != null
                            ? request.getPaymentMeans().getPaymentMeansCode() : null)
                    .paymentAccountId(request.getPaymentMeans() != null
                            ? request.getPaymentMeans().getPaymentAccountId() : null)
                    .paymentTerms(request.getPaymentTerms())
                    // Calculated totals
                    .sumOfLineNetAmounts(totals.get("sumOfLines"))
                    .totalAmountWithoutTax(totals.get("totalWithoutTax"))
                    .totalTaxAmount(totals.get("totalTax"))
                    .totalAmountWithTax(totals.get("totalWithTax"))
                    .amountDueForPayment(totals.get("amountDue"))
                    .status("QUEUED")
                    .build();

            invoiceRepository.save(invoice);

            // 5. Save line items
            invoiceLineRepository.saveAll(lines);

            // 6. Save VAT breakdown
            vatBreakdownRepository.saveAll(vatBreakdown);

            log.info("Invoice saved to DB — uuid: {}, lines: {}, vat categories: {}",
                    invoiceUuid,
                    lines.size(),
                    vatBreakdown.size());

            // 7. Publish to Kafka
            kafkaTemplate.send(
                    "invoices.submitted",
                    request.getSellerVatin(), // partition key = tenant
                    invoiceUuid
            );

            log.info("Invoice published to Kafka — uuid: {}", invoiceUuid);

            // 8. Return immediately to client
            return InvoiceResponse.builder()
                    .invoiceUuid(invoiceUuid)
                    .status("QUEUED")
                    .receivedAt(Instant.now())
                    .message("Invoice received and queued for processing")
                    .build();

        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static final UUID SELLER_NAMESPACE =
            UUID.fromString("e0bc4ac8-b025-46e5-a76d-0c893fc3027e"); // same PINT-OM namespace as UuidGenerationStage

    private String generateSellerUuid(String sellerVatin) {
        try {
            java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
            byte[] namespaceBytes = new byte[16];
            long msb = SELLER_NAMESPACE.getMostSignificantBits();
            long lsb = SELLER_NAMESPACE.getLeastSignificantBits();
            for (int i = 0; i < 8; i++) {
                namespaceBytes[i]     = (byte) (msb >>> (56 - i * 8));
                namespaceBytes[i + 8] = (byte) (lsb >>> (56 - i * 8));
            }
            String seed = "seller:" + (sellerVatin == null ? "" : sellerVatin.trim());
            sha1.update(namespaceBytes);
            sha1.update(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] hash = sha1.digest();
            hash[6] &= 0x0f;
            hash[6] |= 0x50;
            hash[8] &= 0x3f;
            hash[8] |= 0x80;
            long m = 0, l = 0;
            for (int i = 0; i < 8; i++) m = (m << 8) | (hash[i] & 0xff);
            for (int i = 8; i < 16; i++) l = (l << 8) | (hash[i] & 0xff);
            return new UUID(m, l).toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-1 not available", e);
        }
    }

    /**
     * Get current status of an invoice by UUID.
     */
    public Mono<InvoiceResponse> getStatus(String invoiceUuid) {

        return Mono.fromCallable(() ->
                invoiceRepository.findByInvoiceUuid(invoiceUuid)
                        .map(invoice -> InvoiceResponse.builder()
                                .invoiceUuid(invoice.getInvoiceUuid())
                                .status(invoice.getStatus())
                                .receivedAt(invoice.getCreatedAt()
                                        .toInstant(java.time.ZoneOffset.UTC))
                                .message("Invoice status: " + invoice.getStatus())
                                .errorDetail(invoice.getErrorDetail())
                                .build())
                        .orElse(InvoiceResponse.builder()
                                .invoiceUuid(invoiceUuid)
                                .status("NOT_FOUND")
                                .message("Invoice not found")
                                .build())
        ).subscribeOn(Schedulers.boundedElastic());
    }
}