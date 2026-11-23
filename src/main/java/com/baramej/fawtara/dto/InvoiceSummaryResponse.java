package com.baramej.fawtara.dto;

import com.baramej.fawtara.entity.Invoice;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Builder
public class InvoiceSummaryResponse {

    // Identifiers
    private String invoiceUuid;
    private String invoiceUuidV5;
    private String tddUuid;
    private String invoiceNumber;
    private String clientId;
    private String source;
    private String environment;
    private String invoiceTypeCode;
    private String transactionType;
    private String deliveryStatus;
    private String taxStatus;
    private String routingScenario;
    private String receiverParticipantId;
    private LocalDateTime transmittedAt;
    private LocalDateTime completedAt;
    private String status;
    private String errorDetail;

    // Dates
    private LocalDate issueDate;
    private String issueTime;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;


    // Seller
    private String sellerName;
    private String sellerVatin;

    // Buyer
    private String buyerName;
    private String buyerVatin;

    // Amounts
    private BigDecimal totalAmountWithoutTax;
    private BigDecimal totalTaxAmount;
    private BigDecimal totalAmountWithTax;
    private BigDecimal amountDueForPayment;
    private String currencyCode;

    // Storage keys (use to build download URLs)
    private String minioXmlKey;
    private String minioQrKey;
    private String minioTddKey;

    // Download URLs (relative — client appends base URL)
    private String qrDownloadUrl;
    private String xmlDownloadUrl;
    private String tddDownloadUrl;

    public static InvoiceSummaryResponse from(Invoice inv) {
        return InvoiceSummaryResponse.builder()
                .invoiceUuid(inv.getInvoiceUuid())
                .invoiceUuidV5(inv.getInvoiceUuidV5())
                .tddUuid(inv.getTddUuid())
                .invoiceNumber(inv.getInvoiceNumber())
                .clientId(inv.getClientId())
                .source(inv.getSource())
                .environment(inv.getEnvironment())
                .invoiceTypeCode(inv.getInvoiceTypeCode())
                .transactionType(inv.getTransactionType())
                .deliveryStatus(inv.getDeliveryStatus())
                .taxStatus(inv.getTaxStatus())
                .routingScenario(inv.getRoutingScenario())
                .receiverParticipantId(inv.getReceiverParticipantId())
                .transmittedAt(inv.getTransmittedAt())
                .completedAt(inv.getCompletedAt())
                .status(inv.getStatus())
                .errorDetail(inv.getErrorDetail())
                .issueDate(inv.getIssueDate())
                .issueTime(inv.getIssueTime())
                .createdAt(inv.getCreatedAt())
                .updatedAt(inv.getUpdatedAt())
                .sellerName(inv.getSellerName())
                .sellerVatin(inv.getSellerVatin())
                .buyerName(inv.getBuyerName())
                .buyerVatin(inv.getBuyerVatin())
                .totalAmountWithoutTax(inv.getTotalAmountWithoutTax())
                .totalTaxAmount(inv.getTotalTaxAmount())
                .totalAmountWithTax(inv.getTotalAmountWithTax())
                .amountDueForPayment(inv.getAmountDueForPayment())
                .currencyCode(inv.getCurrencyCode())
                .minioXmlKey(inv.getMinioXmlKey())
                .minioQrKey(inv.getMinioQrKey())
                .minioTddKey(inv.getMinioTddKey())
                // Convenience download URLs
                .qrDownloadUrl("/api/v1/invoice/" +
                        inv.getInvoiceUuid() + "/qr")
                .xmlDownloadUrl("/api/v1/invoice/" +
                        inv.getInvoiceUuid() + "/xml")
                .tddDownloadUrl("/api/v1/invoice/" +
                        inv.getInvoiceUuid() + "/tdd")
                .build();
    }
}