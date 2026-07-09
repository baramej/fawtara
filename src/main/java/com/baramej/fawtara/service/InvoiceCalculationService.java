package com.baramej.fawtara.service;

import com.baramej.fawtara.dto.InvoiceLineDto;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Calculates all totals and VAT breakdown
 */
@Service
public class InvoiceCalculationService {

    /**
     * Build InvoiceLine entities from DTOs.
     * Calculates lineNetAmount = quantity × unitPrice for each line.
     */
    public List<InvoiceLine> buildLines(
            String invoiceUuid,
            List<InvoiceLineDto> lineDtos) {

        List<InvoiceLine> lines = new ArrayList<>();

        for (int i = 0; i < lineDtos.size(); i++) {
            InvoiceLineDto dto = lineDtos.get(i);

            // IBT-131 Line net amount = quantity × unit price
            BigDecimal lineNetAmount = dto.getQuantity()
                    .multiply(dto.getUnitPrice())
                    .setScale(2, RoundingMode.HALF_UP);

            // Calculate VAT amount for this line
            BigDecimal vatAmount = BigDecimal.ZERO;
            if (dto.getVatRate() != null
                    && dto.getVatRate().compareTo(BigDecimal.ZERO) > 0) {
                vatAmount = lineNetAmount
                        .multiply(dto.getVatRate())
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            }

            // Use client-provided lineId or auto-assign
            String lineId = (dto.getLineId() != null && !dto.getLineId().isBlank())
                    ? dto.getLineId()
                    : String.valueOf(i + 1);

            InvoiceLine line = InvoiceLine.builder()
                    .invoiceUuid(invoiceUuid)
                    .lineId(lineId)
                    .lineNote(dto.getLineNote())
                    .quantity(dto.getQuantity())
                    .unitCode(dto.getUnitCode())
                    .lineNetAmount(lineNetAmount)
                    .unitPrice(dto.getUnitPrice())
                    .priceDiscount(dto.getPriceDiscount())
                    .grossPrice(dto.getGrossPrice())
                    .vatCategoryCode(dto.getVatCategoryCode())
                    .vatRate(dto.getVatRate())
                    .vatAmount(vatAmount)
                    .vatExemptionReasonText(dto.getVatExemptionReasonText())
                    .vatExemptionReasonCode(dto.getVatExemptionReasonCode())
                    .itemName(dto.getItemName())
                    .itemDescription(dto.getItemDescription())
                    .itemType(dto.getItemType())
                    .hsCode(dto.getHsCode())
                    .sellerItemId(dto.getSellerItemId())
                    .serviceTypeCode(dto.getServiceTypeCode())
                    .isicCode(dto.getIsicCode())
                    .purchaseOrderLineRef(dto.getPurchaseOrderLineRef())
                    .build();

            lines.add(line);
        }

        return lines;
    }

    /**
     * Build VAT breakdown grouped by category code.
     * IBG-23 — one entry per distinct VAT category used.
     */
    public List<InvoiceVatBreakdown> buildVatBreakdown(
            String invoiceUuid,
            List<InvoiceLine> lines) {

        // Group lines by VAT category code
        Map<String, List<InvoiceLine>> grouped = new LinkedHashMap<>();
        for (InvoiceLine line : lines) {
            grouped
                    .computeIfAbsent(line.getVatCategoryCode(), k -> new ArrayList<>())
                    .add(line);
        }

        List<InvoiceVatBreakdown> breakdown = new ArrayList<>();

        for (Map.Entry<String, List<InvoiceLine>> entry : grouped.entrySet()) {
            String categoryCode = entry.getKey();
            List<InvoiceLine> categoryLines = entry.getValue();

            BigDecimal taxableAmount = categoryLines.stream()
                    .map(InvoiceLine::getLineNetAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);

            BigDecimal taxAmount = categoryLines.stream()
                    .map(l -> l.getVatAmount() != null ? l.getVatAmount() : BigDecimal.ZERO)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);

            BigDecimal vatRate = categoryLines.get(0).getVatRate();

            // NEW — carry exemption reason from first line in category
            String exemptionReasonCode = categoryLines.get(0).getVatExemptionReasonCode();
            String exemptionReasonText = categoryLines.get(0).getVatExemptionReasonText();

            breakdown.add(InvoiceVatBreakdown.builder()
                    .invoiceUuid(invoiceUuid)
                    .vatCategoryCode(categoryCode)
                    .vatRate(vatRate)
                    .taxableAmount(taxableAmount)
                    .taxAmount(taxAmount)
                    .exemptionReasonCode(exemptionReasonCode)
                    .exemptionReasonText(exemptionReasonText)
                    .build());
        }

        return breakdown;
    }

    /**
     * Calculate document totals from lines and VAT breakdown.
     * Returns a map of IBT codes to calculated values.
     */
    public Map<String, BigDecimal> calculateTotals(
            List<InvoiceLine> lines,
            List<InvoiceVatBreakdown> vatBreakdown) {

        Map<String, BigDecimal> totals = new HashMap<>();

        // IBT-106 — Sum of all line net amounts
        BigDecimal sumOfLines = lines.stream()
                .map(InvoiceLine::getLineNetAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        // IBT-109  Invoice total without TAX
        // (sum of lines - allowances + charges)
        // For now: no doc-level allowances/charges imp imp **
        BigDecimal totalWithoutTax = sumOfLines
                .setScale(2, RoundingMode.HALF_UP);

        // IBT-110 — Total TAX amount
        BigDecimal totalTax = vatBreakdown.stream()
                .map(InvoiceVatBreakdown::getTaxAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        // IBT-112 — Invoice total with TAX
        BigDecimal totalWithTax = totalWithoutTax.add(totalTax)
                .setScale(2, RoundingMode.HALF_UP);

        // IBT-115 — Amount due for payment (same as total with tax
        // when no prepaid amounts)
        BigDecimal amountDue = totalWithTax;

        totals.put("sumOfLines", sumOfLines);
        totals.put("totalWithoutTax", totalWithoutTax);
        totals.put("totalTax", totalTax);
        totals.put("totalWithTax", totalWithTax);
        totals.put("amountDue", amountDue);

        return totals;
    }
}