package com.baramej.fawtara.service;

import com.baramej.fawtara.dto.*;
import com.baramej.fawtara.entity.*;
import com.baramej.fawtara.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import com.baramej.fawtara.webhook.OdooWebhookService;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final InvoiceVatBreakdownRepository vatBreakdownRepository;
    private final InvoiceCalculationService calculationService;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final OdooWebhookService odooWebhookService;
    private final OutboxService outboxService;
    private final InvoiceEventRepository invoiceEventRepository;
    private final TransactionTemplate transactionTemplate;



    /** Backwards-compatible entry point — treated as a direct API call. */
    public Mono<InvoiceResponse> accept(InvoiceRequest request, Client client) {
        return accept(request, client, "API", "PRODUCTION", null);
    }

    public Mono<InvoiceResponse> accept(InvoiceRequest request, Client client,
                                        String source, String environment) {
        return accept(request, client, source, environment, null);
    }

    public Mono<InvoiceResponse> accept(InvoiceRequest request, Client client,
                                        String source, String environment,
                                        String idempotencyKey) {
        return Mono.fromCallable(() -> acceptSync(request, client, source, environment, idempotencyKey))
                .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Intake: idempotency → duplicate guard → persist invoice + lines + VAT +
     * outbox row in ONE transaction → push to Odoo after commit.
     * Kafka publishing is done by OutboxRelay once the transaction is committed.
     */
    public InvoiceResponse acceptSync(InvoiceRequest request, Client client,
                                      String source, String environment,
                                      String idempotencyKey) {

        final String env = environment != null ? environment : "PRODUCTION";
        final String clientId = client != null ? client.getClientId() : null;
        final String key = (idempotencyKey == null || idempotencyKey.isBlank())
                ? null : idempotencyKey.trim();

        // ── 1. Idempotency — same key from same client returns the original ──
        if (key != null && clientId != null) {
            Optional<Invoice> existing = invoiceRepository.findByClientIdAndIdempotencyKey(clientId, key);
            if (existing.isPresent()) {
                Invoice inv = existing.get();
                log.info("Idempotent replay — key: {}, uuid: {}", key, inv.getInvoiceUuid());
                return InvoiceResponse.builder()
                        .invoiceUuid(inv.getInvoiceUuid())
                        .status(inv.getStatus())
                        .receivedAt(inv.getCreatedAt().toInstant(java.time.ZoneOffset.UTC))
                        .message("Duplicate request (Idempotency-Key) — original invoice returned")
                        .errorDetail(inv.getErrorDetail())
                        .build();
            }
        }

        // ── 2. Duplicate guard — same seller/number/type/env still active ──
        invoiceRepository
                .findFirstByCompanyVatinAndInvoiceNumberAndInvoiceTypeCodeAndEnvironmentAndDupGuardTrue(
                        request.getSellerVatin(), request.getInvoiceNumber(),
                        request.getInvoiceTypeCode(), env)
                .ifPresent(dup -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Invoice " + request.getInvoiceNumber() + " (type " + request.getInvoiceTypeCode()
                                    + ") already submitted — uuid " + dup.getInvoiceUuid()
                                    + ", status " + dup.getStatus()
                                    + ". Resubmission is allowed only after VALIDATION_FAILED or CANCELLED.");
                });

        final String invoiceUuid = UUID.randomUUID().toString();
        final Invoice[] savedInvoice = new Invoice[1];
        final List<InvoiceLine>[] savedLines = new List[1];

        log.info("Invoice received — number: {}, type: {}, seller: {}, uuid: {}, client: {}",
                request.getInvoiceNumber(), request.getInvoiceTypeCode(),
                request.getSellerVatin(), invoiceUuid, clientId != null ? clientId : "anonymous");

        // ── 3. Persist everything atomically ──
        try {
            transactionTemplate.executeWithoutResult(tx -> {

                String buyerName = request.getBuyerName();
                String buyerVatin = request.getBuyerVatin();
                String buyerCountryCode;

                if ("B2C".equals(request.getTransactionType())) {
                    if (buyerName == null || buyerName.isBlank()) buyerName = "General customer";
                    if (buyerVatin == null || buyerVatin.isBlank()) buyerVatin = "997770000099";
                    buyerCountryCode = "OM";
                } else {
                    buyerCountryCode = request.getBuyerAddress() != null
                            ? request.getBuyerAddress().getCountryCode() : null;
                }

                String sellerUuid = null;
                if ("B2C".equals(request.getTransactionType())) {
                    sellerUuid = request.getSellerUuid();
                    if (sellerUuid == null || sellerUuid.isBlank()) {
                        sellerUuid = generateSellerUuid(request.getSellerVatin()); // corrected in Phase 2
                    }
                }

                List<InvoiceLine> lines = calculationService.buildLines(invoiceUuid, request.getLines());
                List<InvoiceVatBreakdown> vatBreakdown = calculationService.buildVatBreakdown(invoiceUuid, lines);
                Map<String, BigDecimal> totals = calculationService.calculateTotals(lines, vatBreakdown);

                Invoice invoice = Invoice.builder()
                        .invoiceUuid(invoiceUuid)
                        .invoiceNumber(request.getInvoiceNumber())
                        .companyVatin(request.getSellerVatin())
                        .clientId(clientId)
                        .environment(env)
                        .source(source != null ? source : "API")
                        .idempotencyKey(key)
                        .invoiceTypeCode(request.getInvoiceTypeCode())
                        .transactionType(request.getTransactionType())
                        .issueDate(LocalDate.parse(request.getIssueDate()))
                        .issueTime(request.getIssueTime())
                        .currencyCode(request.getCurrencyCode() != null ? request.getCurrencyCode() : "OMR")
                        .taxAccountingCurrency(request.getTaxAccountingCurrency())
                        .paymentDueDate(request.getPaymentDueDate() != null
                                ? LocalDate.parse(request.getPaymentDueDate()) : null)
                        .buyerReference(request.getBuyerReference())
                        .projectReference(request.getProjectReference())
                        .contractReference(request.getContractReference())
                        .purchaseOrderRef(request.getPurchaseOrderReference())
                        .invoiceNote(request.getInvoiceNote())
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
                        .buyerName(buyerName)
                        .buyerVatin(buyerVatin)
                        .buyerTrn(request.getBuyerTrn())
                        .buyerCountryCode(buyerCountryCode)
                        .buyerCity(request.getBuyerAddress() != null ? request.getBuyerAddress().getCity() : null)
                        .buyerPostCode(request.getBuyerAddress() != null ? request.getBuyerAddress().getPostCode() : null)
                        .buyerAddressLine1(request.getBuyerAddress() != null ? request.getBuyerAddress().getAddressLine1() : null)
                        .buyerAddressLine2(request.getBuyerAddress() != null ? request.getBuyerAddress().getAddressLine2() : null)
                        .buyerAddressLine3(request.getBuyerAddress() != null ? request.getBuyerAddress().getAddressLine3() : null)
                        .buyerContactName(request.getBuyerContactName())
                        .buyerContactPhone(request.getBuyerContactPhone())
                        .buyerContactEmail(request.getBuyerContactEmail())
                        .precedingInvoiceNumber(request.getPrecedingInvoice() != null
                                ? request.getPrecedingInvoice().getPrecedingInvoiceNumber() : null)
                        .precedingInvoiceUuid(request.getPrecedingInvoice() != null
                                ? request.getPrecedingInvoice().getPrecedingInvoiceUuid() : null)
                        .precedingReasonCode(request.getPrecedingInvoice() != null
                                ? request.getPrecedingInvoice().getCreditNoteReasonCode() : null)
                        .precedingInvoiceDate(request.getPrecedingInvoice() != null
                                && request.getPrecedingInvoice().getPrecedingInvoiceDate() != null
                                ? LocalDate.parse(request.getPrecedingInvoice().getPrecedingInvoiceDate()) : null)
                        .actualDeliveryDate(request.getActualDeliveryDate() != null
                                ? LocalDate.parse(request.getActualDeliveryDate()) : null)
                        .deliverToPartyName(request.getDeliverToPartyName())
                        .customsDeclarationNumber(request.getCustomsDeclarationNumber())
                        .incoterms(request.getIncoterms())
                        .paymentMeansCode(request.getPaymentMeans() != null
                                ? request.getPaymentMeans().getPaymentMeansCode() : null)
                        .paymentAccountId(request.getPaymentMeans() != null
                                ? request.getPaymentMeans().getPaymentAccountId() : null)
                        .paymentTerms(request.getPaymentTerms())
                        .sumOfLineNetAmounts(totals.get("sumOfLines"))
                        .totalAmountWithoutTax(totals.get("totalWithoutTax"))
                        .totalTaxAmount(totals.get("totalTax"))
                        .totalAmountWithTax(totals.get("totalWithTax"))
                        .amountDueForPayment(totals.get("amountDue"))
                        .status("QUEUED")
                        .build();

                invoiceRepository.saveAndFlush(invoice);   // flush → unique index violations surface here
                invoiceLineRepository.saveAll(lines);
                vatBreakdownRepository.saveAll(vatBreakdown);

                invoiceEventRepository.save(InvoiceEvent.builder()
                        .invoiceUuid(invoiceUuid)
                        .eventType("RECEIVED")
                        .toStatus("QUEUED")
                        .actor(clientId != null ? clientId : "anonymous")
                        .detail("source=" + invoice.getSource() + ", env=" + env
                                + (key != null ? ", idempotencyKey=" + key : ""))
                        .build());

                outboxService.enqueue(invoiceUuid, Topics.INVOICE_SUBMITTED,
                        request.getSellerVatin(), invoiceUuid);

                savedInvoice[0] = invoice;
                savedLines[0] = lines;
            });
        } catch (DataIntegrityViolationException e) {
            // Race: a parallel request inserted the same invoice / idempotency key first
            log.warn("Duplicate rejected by DB constraint — number: {}, seller: {}",
                    request.getInvoiceNumber(), request.getSellerVatin());
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Invoice " + request.getInvoiceNumber()
                            + " already submitted (concurrent request or same Idempotency-Key)");
        }

        log.info("Invoice saved + queued via outbox — uuid: {}, lines: {}",
                invoiceUuid, savedLines[0].size());

        // ── 4. After commit: make it visible in Odoo (best effort) ──
        odooWebhookService.pushInvoice(savedInvoice[0], savedLines[0]);

        return InvoiceResponse.builder()
                .invoiceUuid(invoiceUuid)
                .status("QUEUED")
                .receivedAt(Instant.now())
                .message("Invoice received and queued for processing")
                .build();
    }

    public Mono<InvoiceResponse> getStatus(String invoiceUuid, Client client) {
        return Mono.fromCallable(() -> {

            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            // Non-admin clients can only see their own invoices
            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Access denied to invoice: " + invoiceUuid);
            }

            return InvoiceResponse.builder()
                    .invoiceUuid(invoice.getInvoiceUuid())
                    .status(invoice.getStatus())
                    .receivedAt(invoice.getCreatedAt()
                            .toInstant(java.time.ZoneOffset.UTC))
                    .message("Invoice status: " + invoice.getStatus())
                    .errorDetail(invoice.getErrorDetail())
                    .build();

        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static final UUID SELLER_NAMESPACE =
            UUID.fromString("e0bc4ac8-b025-46e5-a76d-0c893fc3027e");

    private String generateSellerUuid(String sellerVatin) {
        try {
            java.security.MessageDigest sha1 =
                    java.security.MessageDigest.getInstance("SHA-1");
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
}