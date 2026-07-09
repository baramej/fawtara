package com.baramej.fawtara.dto;

import lombok.Builder;
import lombok.Data;
import java.time.Instant;

/**
 * Response returned to client after invoice submission.
 * Returned immediately — client does not wait for processing.
 */
@Data
@Builder
public class InvoiceResponse {

    /** Tracking ID — use this to poll for status */
    private String invoiceUuid;

    /** Current status — always QUEUED at submission time */
    private String status;

    /** When we received the invoice */
    private Instant receivedAt;

    /** Human readable message */
    private String message;

    /** Detailed error/validation failure reason, populated only when status is a failure state */
    private String errorDetail;
}