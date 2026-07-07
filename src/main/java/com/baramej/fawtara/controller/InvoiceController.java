package com.baramej.fawtara.controller;

import com.baramej.fawtara.dto.InvoiceRequest;
import com.baramej.fawtara.dto.InvoiceResponse;
import com.baramej.fawtara.service.InvoiceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/v1/invoice")
@RequiredArgsConstructor
@Slf4j
public class InvoiceController {

    private final InvoiceService invoiceService;

    /**
     * POST /api/v1/invoice
     * Submit an invoice for processing.
     * will rreturns 202 Accepted immediately with tracking UUID.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<InvoiceResponse> submit(
            @Valid @RequestBody InvoiceRequest request) {

        return invoiceService.accept(request);
    }

    /**
     * GET /api/v1/invoice/{invoiceUuid}
     * Polls for current status of a submitted invoice.
     */
    @GetMapping("/{invoiceUuid}")
    public Mono<InvoiceResponse> status(
            @PathVariable String invoiceUuid) {

        return invoiceService.getStatus(invoiceUuid);
    }
}