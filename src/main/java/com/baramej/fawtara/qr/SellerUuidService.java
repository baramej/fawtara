package com.baramej.fawtara.qr;

import com.baramej.fawtara.config.QrProperties;
import com.baramej.fawtara.entity.Invoice;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Builds QR / Seller UUID inputs from an invoice using one consistent amount format. */
@Component
@RequiredArgsConstructor
public class SellerUuidService {

    private final QrProperties qrProperties;

    public OmanQrCode.Fields fieldsFor(Invoice inv) {
        // Profit-margin invoices (type 02) arrive with the transaction-type bitmap in Phase 3
        return OmanQrCode.standard(
                inv.getInvoiceNumber(),
                inv.getSellerName(),
                inv.getSellerVatin(),
                inv.getIssueDate().toString(),
                inv.getIssueTime() != null ? inv.getIssueTime() : "00:00:00",
                amount(inv.getTotalAmountWithTax()),
                amount(inv.getTotalTaxAmount()));
    }

    public String compute(Invoice inv) {
        return OmanQrCode.sellerUuid(fieldsFor(inv));
    }

    private String amount(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v)
                .setScale(qrProperties.getAmountDecimals(), RoundingMode.HALF_UP)
                .toPlainString();
    }
}