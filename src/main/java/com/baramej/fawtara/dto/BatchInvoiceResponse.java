package com.baramej.fawtara.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class BatchInvoiceResponse {

    private String batchId;
    private int totalSubmitted;
    private int accepted;
    private int rejected;
    private List<BatchItemResult> results;

    @Data
    @Builder
    public static class BatchItemResult {
        private int rowNumber;
        private String invoiceNumber;
        private String invoiceUuid;   // null if rejected
        private String status;        // QUEUED or REJECTED
        private String errorMessage;  // null if accepted
    }
}