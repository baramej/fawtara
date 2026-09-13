package com.baramej.fawtara.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
public class BatchInvoiceRequest {

    @NotEmpty(message = "Invoice list cannot be empty")
    @Size(max = 100, message = "Maximum 100 invoices per batch")
    private List<InvoiceRequest> invoices;  // no @Valid here — we validate per-row manually

    private String batchReference;
}