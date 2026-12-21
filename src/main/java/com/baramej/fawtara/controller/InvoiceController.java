package com.baramej.fawtara.controller;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.dto.InvoiceRequest;
import com.baramej.fawtara.dto.InvoiceResponse;
import com.baramej.fawtara.dto.InvoiceSummaryResponse;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.pdf.PdfInvoiceService;
import com.baramej.fawtara.repository.InvoiceLineRepository;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.service.InvoiceService;
import com.baramej.fawtara.storage.MinioService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import com.baramej.fawtara.dto.BatchInvoiceRequest;
import com.baramej.fawtara.dto.BatchInvoiceResponse;
import java.util.ArrayList;
import java.util.UUID;
import java.util.List;

@RestController
@RequestMapping("/api/v1/invoice")
@RequiredArgsConstructor
@Slf4j
public class InvoiceController {

    private final InvoiceService invoiceService;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final MinioService minioService;
    private final MinioProperties minioProperties;
    private final PdfInvoiceService pdfInvoiceService;
    private final com.baramej.fawtara.service.InvoiceTimelineService timelineService;


    // ── POST /api/v1/invoice ───────────────────────────────────
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<InvoiceResponse> submit(
            @Valid @RequestBody InvoiceRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        // Enforce seller VATIN = client's registered VATIN
        if (client != null && !"BARAMEJ_ADMIN".equals(client.getVatin())) {
            request.setSellerVatin(client.getVatin());
        }

        return invoiceService.accept(request, client,
                resolveSource(httpRequest), resolveEnvironment(httpRequest), idempotencyKey);
    }

    // ── POST /api/v1/invoice/batch ─────────────────────────────
    @PostMapping("/batch")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<BatchInvoiceResponse> submitBatch(
            @Valid @RequestBody BatchInvoiceRequest batchRequest,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");
        String source = resolveSource(httpRequest);
        String environment = resolveEnvironment(httpRequest);

        return Mono.fromCallable(() -> {

            String batchId = UUID.randomUUID().toString();
            List<BatchInvoiceResponse.BatchItemResult> results = new ArrayList<>();
            int accepted = 0;
            int rejected = 0;

            log.info("Batch received — batchId: {}, count: {}, client: {}",
                    batchId,
                    batchRequest.getInvoices().size(),
                    client != null ? client.getClientId() : "anonymous");

            for (int i = 0; i < batchRequest.getInvoices().size(); i++) {
                InvoiceRequest req = batchRequest.getInvoices().get(i);
                int rowNum = i + 1;

                try {
                    // Enforce seller VATIN from API key
                    if (client != null && !"BARAMEJ_ADMIN".equals(client.getVatin())) {
                        req.setSellerVatin(client.getVatin());
                    }

                    // Basic validation before accepting
                    validateBatchRow(req, rowNum);

                    // Accept the invoice (same as single submit)
                    // Same intake path as single submit — own transaction per row.
                    // Per-row idempotency key = batchReference + row number (safe re-upload).
                    String rowKey = batchRequest.getBatchReference() != null
                            ? batchRequest.getBatchReference() + "#" + rowNum : null;
                    InvoiceResponse response = invoiceService
                            .acceptSync(req, client, source, environment, rowKey);

                    results.add(BatchInvoiceResponse.BatchItemResult.builder()
                            .rowNumber(rowNum)
                            .invoiceNumber(req.getInvoiceNumber())
                            .invoiceUuid(response != null ? response.getInvoiceUuid() : null)
                            .status("QUEUED")
                            .build());
                    accepted++;

                } catch (Exception e) {
                    log.warn("Batch row {} rejected — invoice: {}, reason: {}",
                            rowNum, req.getInvoiceNumber(), e.getMessage());

                    results.add(BatchInvoiceResponse.BatchItemResult.builder()
                            .rowNumber(rowNum)
                            .invoiceNumber(req.getInvoiceNumber())
                            .status("REJECTED")
                            .errorMessage(e instanceof ResponseStatusException rse
                                    ? rse.getReason() : e.getMessage())
                            .build());
                    rejected++;
                }
            }

            log.info("Batch complete — batchId: {}, accepted: {}, rejected: {}",
                    batchId, accepted, rejected);

            return BatchInvoiceResponse.builder()
                    .batchId(batchId)
                    .totalSubmitted(batchRequest.getInvoices().size())
                    .accepted(accepted)
                    .rejected(rejected)
                    .results(results)
                    .build();

        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── Submission channel / environment ──────────────────────
    private static final java.util.Set<String> ALLOWED_SOURCES =
            java.util.Set.of("API", "PORTAL", "EXCEL", "ODOO");

    /** Odoo sends X-Fawtara-Source: PORTAL | EXCEL. Anything else is a direct API call. */
    private String resolveSource(HttpServletRequest httpRequest) {
        String header = httpRequest.getHeader("X-Fawtara-Source");
        if (header == null) return "API";
        String v = header.trim().toUpperCase();
        return ALLOWED_SOURCES.contains(v) ? v : "API";
    }

    private String resolveEnvironment(HttpServletRequest httpRequest) {
        Object env = httpRequest.getAttribute("apiKeyEnvironment");
        return env != null ? env.toString() : "PRODUCTION";
    }

    private void validateBatchRow(InvoiceRequest req, int rowNum) {
        List<String> errors = new ArrayList<>();

        if (req.getInvoiceNumber() == null || req.getInvoiceNumber().isBlank())
            errors.add("invoiceNumber is required");
        if (req.getInvoiceTypeCode() == null)
            errors.add("invoiceTypeCode is required");
        if (req.getIssueDate() == null || req.getIssueDate().isBlank())
            errors.add("issueDate is required");
        if (req.getSellerVatin() == null || req.getSellerVatin().isBlank())
            errors.add("sellerVatin is required");
        if (req.getBuyerVatin() == null || req.getBuyerVatin().isBlank())
            errors.add("buyerVatin is required");
        if (req.getLines() == null || req.getLines().isEmpty())
            errors.add("at least one invoice line is required");
        if (req.getSellerAddress() == null)
            errors.add("sellerAddress is required");

        if (!errors.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Row " + rowNum + ": " + String.join(", ", errors));
        }
    }

    // ── GET /api/v1/invoice ────────────────────────────────────
    @GetMapping
    public Mono<ResponseEntity<List<InvoiceSummaryResponse>>> listInvoices(
            HttpServletRequest httpRequest,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String updatedSince) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            List<Invoice> invoices;
            boolean admin = client == null || "BARAMEJ_ADMIN".equals(client.getVatin());

            java.time.LocalDateTime since = null;
            if (updatedSince != null && !updatedSince.isBlank()) {
                try {
                    since = java.time.LocalDateTime.parse(updatedSince.trim().replace(' ', 'T'));
                } catch (java.time.format.DateTimeParseException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "updatedSince must be ISO date-time, e.g. 2026-09-23T09:45:00");
                }
            }

            if (since != null) {
                invoices = admin
                        ? invoiceRepository.findByUpdatedAtAfterOrderByUpdatedAtAsc(since)
                        : invoiceRepository.findByClientIdAndUpdatedAtAfterOrderByUpdatedAtAsc(
                        client.getClientId(), since);
            } else if (admin) {
                invoices = invoiceRepository.findAll();
            } else {
                invoices = invoiceRepository
                        .findByClientIdOrderByCreatedAtDesc(client.getClientId());
            }

            List<InvoiceSummaryResponse> result = invoices.stream()
                    .filter(inv -> status == null || status.equals(inv.getStatus()))
                    .map(InvoiceSummaryResponse::from)
                    .toList();

            return ResponseEntity.ok(result);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── GET /api/v1/invoice/{invoiceUuid} ──────────────────────
    @GetMapping("/{invoiceUuid}")
    public Mono<InvoiceResponse> status(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");
        return invoiceService.getStatus(invoiceUuid, client);
    }

    // ── GET /api/v1/invoice/{invoiceUuid}/summary ──────────────
    @GetMapping("/{invoiceUuid}/summary")
    public Mono<ResponseEntity<InvoiceSummaryResponse>> getSummary(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            // Ownership check
            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Access denied to invoice: " + invoiceUuid);
            }

            return ResponseEntity.ok(InvoiceSummaryResponse.from(invoice));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── GET /api/v1/invoice/{invoiceUuid}/timeline ─────────────
    @GetMapping("/{invoiceUuid}/timeline")
    public Mono<ResponseEntity<java.util.Map<String, Object>>> getTimeline(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository.findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Invoice not found: " + invoiceUuid));

            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
            }

            java.util.Map<String, Object> body = timelineService.timeline(invoiceUuid);
            body.put("status", invoice.getStatus());
            body.put("deliveryStatus", invoice.getDeliveryStatus());
            body.put("taxStatus", invoice.getTaxStatus());
            return ResponseEntity.ok(body);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── GET /api/v1/invoice/{invoiceUuid}/pdf ──────────────────
    @GetMapping(value = "/{invoiceUuid}/pdf",
            produces = MediaType.APPLICATION_PDF_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadPdf(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Access denied");
            }

            if (invoice.getMinioXmlKey() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "PDF available once the invoice is signed. Status: " + invoice.getStatus());
            }

            List<InvoiceLine> lines = invoiceLineRepository
                    .findByInvoiceUuidOrderByLineIdAsc(invoiceUuid);

            byte[] qrPngBytes = null;
            if (invoice.getMinioQrKey() != null) {
                try {
                    qrPngBytes = minioService.download(
                            invoice.getMinioQrKey(),
                            minioProperties.getBucketQr());
                } catch (Exception e) {
                    log.warn("QR not loaded — PDF without QR: {}", e.getMessage());
                }
            }

            byte[] pdfBytes = pdfInvoiceService.generatePdf(invoice, lines, qrPngBytes);

            String filename = ("381".equals(invoice.getInvoiceTypeCode())
                    ? "credit-note-" : "invoice-")
                    + invoice.getInvoiceNumber() + ".pdf";

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + filename + "\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                    .body(pdfBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── GET /api/v1/invoice/{invoiceUuid}/xml ──────────────────
    @GetMapping(value = "/{invoiceUuid}/xml",
            produces = MediaType.APPLICATION_XML_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadXml(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Invoice not found: " + invoiceUuid));

            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
            }

            if (invoice.getMinioXmlKey() == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "XML not yet generated for: " + invoiceUuid);
            }

            byte[] xmlBytes = minioService.download(
                    invoice.getMinioXmlKey(), minioProperties.getBucketXml());

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + invoiceUuid + ".xml\"")
                    .body(xmlBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── GET /api/v1/invoice/{invoiceUuid}/qr ───────────────────
    @GetMapping(value = "/{invoiceUuid}/qr",
            produces = MediaType.IMAGE_PNG_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadQr(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Invoice not found: " + invoiceUuid));

            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
            }

            if (invoice.getMinioQrKey() == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "QR not yet generated for: " + invoiceUuid);
            }

            byte[] pngBytes = minioService.download(
                    invoice.getMinioQrKey(), minioProperties.getBucketQr());

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + invoiceUuid + "-qr.png\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                    .body(pngBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }

    // ── GET /api/v1/invoice/{invoiceUuid}/tdd ──────────────────
    @GetMapping(value = "/{invoiceUuid}/tdd",
            produces = MediaType.APPLICATION_XML_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadTdd(
            @PathVariable String invoiceUuid,
            HttpServletRequest httpRequest) {

        Client client = (Client) httpRequest.getAttribute("authenticatedClient");

        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Invoice not found: " + invoiceUuid));

            if (client != null
                    && !"BARAMEJ_ADMIN".equals(client.getVatin())
                    && !client.getClientId().equals(invoice.getClientId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
            }

            if (invoice.getMinioTddKey() == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "TDD not available for: " + invoiceUuid);
            }

            byte[] tddBytes = minioService.download(
                    invoice.getMinioTddKey(), minioProperties.getBucketXml());

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + invoiceUuid + "-tdd.xml\"")
                    .body(tddBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }
}


