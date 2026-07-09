package com.baramej.fawtara.controller;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.dto.InvoiceRequest;
import com.baramej.fawtara.dto.InvoiceResponse;
import com.baramej.fawtara.dto.InvoiceSummaryResponse;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.pdf.PdfInvoiceService;
import com.baramej.fawtara.repository.InvoiceLineRepository;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.service.InvoiceService;
import com.baramej.fawtara.storage.MinioService;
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

    /**
     * POST /api/v1/invoice
     * Submit an invoice for processing.
     * Returns 202 Accepted immediately with tracking UUID.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<InvoiceResponse> submit(
            @Valid @RequestBody InvoiceRequest request) {
        return invoiceService.accept(request);
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}
     * Poll for current status of a submitted invoice.
     */
    @GetMapping("/{invoiceUuid}")
    public Mono<InvoiceResponse> status(
            @PathVariable String invoiceUuid) {
        return invoiceService.getStatus(invoiceUuid);
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}/summary
     * Full invoice details including amounts, parties, clearance ID,
     * storage keys, and download URLs.
     */
    @GetMapping("/{invoiceUuid}/summary")
    public Mono<ResponseEntity<InvoiceSummaryResponse>> getSummary(
            @PathVariable String invoiceUuid) {
        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));
            return ResponseEntity.ok(
                    InvoiceSummaryResponse.from(invoice));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}/pdf
     * Generate and download PDF invoice.
     * Only available for CLEARED invoices.
     */
    @GetMapping(value = "/{invoiceUuid}/pdf",
            produces = MediaType.APPLICATION_PDF_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadPdf(
            @PathVariable String invoiceUuid) {
        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            if (!"CLEARED".equals(invoice.getStatus())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "PDF only available for CLEARED invoices. " +
                                "Current status: " + invoice.getStatus());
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
                    log.warn("Could not load QR from MinIO — " +
                                    "PDF will render without QR: {}",
                            e.getMessage());
                }
            }

            byte[] pdfBytes = pdfInvoiceService.generatePdf(
                    invoice, lines, qrPngBytes);

            String filename = ("381".equals(invoice.getInvoiceTypeCode())
                    ? "credit-note-" : "invoice-") +
                    invoice.getInvoiceNumber() + ".pdf";

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + filename + "\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                    .body(pdfBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}/xml
     * Download the signed UBL 2.1 XML.
     */
    @GetMapping(value = "/{invoiceUuid}/xml",
            produces = MediaType.APPLICATION_XML_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadXml(
            @PathVariable String invoiceUuid) {
        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            if (invoice.getMinioXmlKey() == null) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "XML not yet generated for: " + invoiceUuid);
            }

            byte[] xmlBytes = minioService.download(
                    invoice.getMinioXmlKey(),
                    minioProperties.getBucketXml());

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" +
                                    invoiceUuid + ".xml\"")
                    .body(xmlBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}/qr
     * Download the QR code PNG for printing.
     */
    @GetMapping(value = "/{invoiceUuid}/qr",
            produces = MediaType.IMAGE_PNG_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadQr(
            @PathVariable String invoiceUuid) {
        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            if (invoice.getMinioQrKey() == null) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "QR code not yet generated for: " + invoiceUuid);
            }

            byte[] pngBytes = minioService.download(
                    invoice.getMinioQrKey(),
                    minioProperties.getBucketQr());

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" +
                                    invoiceUuid + "-qr.png\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                    .body(pngBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}/tdd
     * Download the Tax Data Document XML.
     */
    @GetMapping(value = "/{invoiceUuid}/tdd",
            produces = MediaType.APPLICATION_XML_VALUE)
    public Mono<ResponseEntity<byte[]>> downloadTdd(
            @PathVariable String invoiceUuid) {
        return Mono.fromCallable(() -> {
            Invoice invoice = invoiceRepository
                    .findByInvoiceUuid(invoiceUuid)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Invoice not found: " + invoiceUuid));

            if (invoice.getMinioTddKey() == null) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "TDD not available for: " + invoiceUuid);
            }

            byte[] tddBytes = minioService.download(
                    invoice.getMinioTddKey(),
                    minioProperties.getBucketXml());

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" +
                                    invoiceUuid + "-tdd.xml\"")
                    .body(tddBytes);

        }).subscribeOn(Schedulers.boundedElastic());
    }
}