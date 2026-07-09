package com.baramej.fawtara.pdf;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.borders.SolidBorder;
import com.itextpdf.layout.element.*;
import com.itextpdf.layout.properties.HorizontalAlignment;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;

/**
 * PDF Invoice Generator.
 *
 * Generates a human-readable PDF invoice that:
 *   - Displays all invoice fields per PINT-OM requirements
 *   - Embeds the QR code (TLV base64) for OTA verification
 *   - Shows clearance ID and OTA stamp
 *   - Supports both tax invoice (380) and credit note (381)
 *
 * The PDF is generated on demand from the stored invoice data.
 * It is NOT stored in MinIO — generated fresh on each request.
 */
@Service
@Slf4j
public class PdfInvoiceService {

    // Baramej brand colors
    private static final DeviceRgb COLOR_PRIMARY =
            new DeviceRgb(0, 84, 166);      // deep blue
    private static final DeviceRgb COLOR_SECONDARY =
            new DeviceRgb(240, 240, 240);   // light grey
    private static final DeviceRgb COLOR_ACCENT =
            new DeviceRgb(0, 160, 80);      // green for CLEARED
    private static final DeviceRgb COLOR_RED =
            new DeviceRgb(200, 30, 30);     // red for failed
    private static final DeviceRgb COLOR_TEXT_LIGHT =
            new DeviceRgb(100, 100, 100);   // muted text
    private static final DeviceRgb COLOR_TABLE_HEADER =
            new DeviceRgb(15, 60, 120);     // dark blue for table header

    /**
     * Generate PDF bytes for an invoice.
     *
     * @param invoice   the invoice entity
     * @param lines     invoice line items
     * @param qrPngBase64 base64 encoded QR PNG from MinIO
     * @return PDF as byte array
     */
    public byte[] generatePdf(
            Invoice invoice,
            List<InvoiceLine> lines,
            byte[] qrPngBytes) {

        ByteArrayOutputStream out = new ByteArrayOutputStream();

        try (PdfDocument pdf = new PdfDocument(new PdfWriter(out));
             Document doc = new Document(pdf, PageSize.A4)) {

            doc.setMargins(36, 36, 36, 36);

            // ── Header ────────────────────────────────────────────
            addHeader(doc, invoice);

            // ── Status banner ─────────────────────────────────────
            addStatusBanner(doc, invoice);

            // ── Seller + Buyer side by side ───────────────────────
            addParties(doc, invoice);

            // ── Invoice details ───────────────────────────────────
            addInvoiceDetails(doc, invoice);

            // ── Line items table ──────────────────────────────────
            addLineItemsTable(doc, lines, invoice.getCurrencyCode());

            // ── VAT summary + totals ──────────────────────────────
            addTotals(doc, invoice);

            // ── QR code + footer ──────────────────────────────────
            addQrAndFooter(doc, invoice, qrPngBytes);

        } catch (Exception e) {
            log.error("PDF generation failed — invoice: {}, error: {}",
                    invoice.getInvoiceUuid(), e.getMessage(), e);
            throw new RuntimeException("PDF generation failed: "
                    + e.getMessage(), e);
        }

        log.info("PDF generated — invoice: {}, size: {} bytes",
                invoice.getInvoiceUuid(), out.size());
        return out.toByteArray();
    }

    // ── Header ────────────────────────────────────────────────────

    private void addHeader(Document doc, Invoice invoice) {
        Table header = new Table(
                UnitValue.createPercentArray(new float[]{60, 40}))
                .setWidth(UnitValue.createPercentValue(100))
                .setMarginBottom(20);

        // Left: Company name + title
        Cell leftCell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPadding(0);

        String docType = "381".equals(invoice.getInvoiceTypeCode())
                ? "CREDIT NOTE" : "TAX INVOICE";

        leftCell.add(new Paragraph(invoice.getSellerName())
                .setFontSize(18)
                .setBold()
                .setFontColor(COLOR_PRIMARY));
        leftCell.add(new Paragraph(docType)
                .setFontSize(24)
                .setBold()
                .setFontColor(COLOR_PRIMARY)
                .setMarginTop(4));
        leftCell.add(new Paragraph("VATIN: " + invoice.getSellerVatin())
                .setFontSize(9)
                .setFontColor(COLOR_TEXT_LIGHT));

        header.addCell(leftCell);

        // Right: Invoice number + date
        Cell rightCell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setTextAlignment(TextAlignment.RIGHT)
                .setPadding(0);

        rightCell.add(new Paragraph("Invoice #")
                .setFontSize(9)
                .setFontColor(COLOR_TEXT_LIGHT));
        rightCell.add(new Paragraph(invoice.getInvoiceNumber())
                .setFontSize(14)
                .setBold()
                .setFontColor(COLOR_PRIMARY));
        rightCell.add(new Paragraph("Issue Date: " +
                invoice.getIssueDate().toString())
                .setFontSize(9)
                .setFontColor(COLOR_TEXT_LIGHT)
                .setMarginTop(4));
        if (invoice.getPaymentDueDate() != null) {
            rightCell.add(new Paragraph("Due Date: " +
                    invoice.getPaymentDueDate().toString())
                    .setFontSize(9)
                    .setFontColor(COLOR_TEXT_LIGHT));
        }

        header.addCell(rightCell);
        doc.add(header);

        // Divider line
        doc.add(new LineSeparator(
                new com.itextpdf.kernel.pdf.canvas.draw
                        .SolidLine(1.5f))
                .setStrokeColor(COLOR_PRIMARY)
                .setMarginBottom(12));
    }

    // ── Status banner ─────────────────────────────────────────────

    private void addStatusBanner(Document doc, Invoice invoice) {
        if ("CLEARED".equals(invoice.getStatus())
                && invoice.getClearanceId() != null) {

            Table banner = new Table(
                    UnitValue.createPercentArray(new float[]{100}))
                    .setWidth(UnitValue.createPercentValue(100))
                    .setMarginBottom(12);

            Cell cell = new Cell()
                    .setBackgroundColor(new DeviceRgb(230, 255, 230))
                    .setBorder(new SolidBorder(COLOR_ACCENT, 1))
                    .setPadding(8);

            cell.add(new Paragraph(
                    "✓  CLEARED BY OMAN TAX AUTHORITY")
                    .setFontSize(10)
                    .setBold()
                    .setFontColor(COLOR_ACCENT));
            cell.add(new Paragraph(
                    "Clearance ID: " + invoice.getClearanceId())
                    .setFontSize(9)
                    .setFontColor(COLOR_ACCENT));

            banner.addCell(cell);
            doc.add(banner);
        }
    }

    // ── Seller + Buyer ────────────────────────────────────────────

    private void addParties(Document doc, Invoice invoice) {
        Table parties = new Table(
                UnitValue.createPercentArray(new float[]{48, 4, 48}))
                .setWidth(UnitValue.createPercentValue(100))
                .setMarginBottom(16);

        // Seller
        parties.addCell(buildPartyCell(
                "SELLER (SUPPLIER)",
                invoice.getSellerName(),
                invoice.getSellerVatin(),
                invoice.getSellerAddressLine1(),
                invoice.getSellerAddressLine2(),
                invoice.getSellerCity(),
                invoice.getSellerContactPhone(),
                invoice.getSellerContactEmail()));

        // Spacer
        parties.addCell(new Cell()
                .setBorder(Border.NO_BORDER));

        // Buyer
        String buyerName = invoice.getBuyerName();
        boolean isB2C = "997770000099".equals(invoice.getBuyerVatin());
        parties.addCell(buildPartyCell(
                "BUYER (CUSTOMER)",
                buyerName,
                isB2C ? "Consumer" : invoice.getBuyerVatin(),
                invoice.getBuyerAddressLine1(),
                invoice.getBuyerAddressLine2(),
                invoice.getBuyerCity(),
                null,
                null));

        doc.add(parties);
    }

    private Cell buildPartyCell(
            String label,
            String name,
            String vatin,
            String line1,
            String line2,
            String city,
            String phone,
            String email) {

        Cell cell = new Cell()
                .setBackgroundColor(COLOR_SECONDARY)
                .setBorder(Border.NO_BORDER)
                .setBorderLeft(new SolidBorder(COLOR_PRIMARY, 3))
                .setPadding(10);

        cell.add(new Paragraph(label)
                .setFontSize(7)
                .setBold()
                .setFontColor(COLOR_TEXT_LIGHT));
        cell.add(new Paragraph(name != null ? name : "")
                .setFontSize(11)
                .setBold()
                .setFontColor(COLOR_PRIMARY)
                .setMarginTop(2));

        if (vatin != null) {
            cell.add(new Paragraph("VATIN: " + vatin)
                    .setFontSize(8)
                    .setFontColor(COLOR_TEXT_LIGHT));
        }
        if (line1 != null) {
            cell.add(new Paragraph(line1)
                    .setFontSize(8)
                    .setFontColor(ColorConstants.BLACK)
                    .setMarginTop(4));
        }
        if (line2 != null && !"N/A".equals(line2)) {
            cell.add(new Paragraph(line2)
                    .setFontSize(8)
                    .setFontColor(ColorConstants.BLACK));
        }
        if (city != null) {
            cell.add(new Paragraph(city + ", Oman")
                    .setFontSize(8)
                    .setFontColor(ColorConstants.BLACK));
        }
        if (phone != null) {
            cell.add(new Paragraph("Tel: " + phone)
                    .setFontSize(8)
                    .setFontColor(COLOR_TEXT_LIGHT)
                    .setMarginTop(4));
        }
        if (email != null) {
            cell.add(new Paragraph(email)
                    .setFontSize(8)
                    .setFontColor(COLOR_TEXT_LIGHT));
        }

        return cell;
    }

    // ── Invoice details ───────────────────────────────────────────

    private void addInvoiceDetails(Document doc, Invoice invoice) {
        Table details = new Table(
                UnitValue.createPercentArray(
                        new float[]{25, 25, 25, 25}))
                .setWidth(UnitValue.createPercentValue(100))
                .setMarginBottom(16);

        addDetailCell(details, "Transaction Type",
                invoice.getTransactionType());
        addDetailCell(details, "Document Type",
                "381".equals(invoice.getInvoiceTypeCode())
                        ? "Credit Note" : "Tax Invoice");
        addDetailCell(details, "Currency",
                invoice.getCurrencyCode());
        addDetailCell(details, "Issue Time",
                invoice.getIssueTime() != null
                        ? invoice.getIssueTime() : "—");

        if (invoice.getContractReference() != null) {
            addDetailCell(details, "Contract Ref",
                    invoice.getContractReference());
        }
        if (invoice.getPurchaseOrderRef() != null) {
            addDetailCell(details, "PO Reference",
                    invoice.getPurchaseOrderRef());
        }

        // Credit note fields
        if ("381".equals(invoice.getInvoiceTypeCode())) {
            addDetailCell(details, "Preceding Invoice",
                    invoice.getPrecedingInvoiceNumber() != null
                            ? invoice.getPrecedingInvoiceNumber()
                            : "—");
            addDetailCell(details, "Reason Code",
                    invoice.getPrecedingReasonCode() != null
                            ? invoice.getPrecedingReasonCode()
                            : "—");
        }

        doc.add(details);
    }

    private void addDetailCell(Table table, String label, String value) {
        Cell cell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPadding(6)
                .setMarginRight(4);

        cell.add(new Paragraph(label)
                .setFontSize(7)
                .setFontColor(COLOR_TEXT_LIGHT)
                .setBold());
        cell.add(new Paragraph(value != null ? value : "—")
                .setFontSize(9)
                .setFontColor(ColorConstants.BLACK));

        table.addCell(cell);
    }

    // ── Line items table ──────────────────────────────────────────

    private void addLineItemsTable(
            Document doc,
            List<InvoiceLine> lines,
            String currency) {

        // Section title
        doc.add(new Paragraph("LINE ITEMS")
                .setFontSize(8)
                .setBold()
                .setFontColor(COLOR_TEXT_LIGHT)
                .setMarginBottom(4));

        Table table = new Table(UnitValue.createPercentArray(
                new float[]{5, 35, 10, 10, 10, 15, 15}))
                .setWidth(UnitValue.createPercentValue(100))
                .setMarginBottom(4);

        // Header row
        String[] headers = {"#", "Description", "Qty", "Unit",
                "Unit Price", "VAT", "Net Amount"};
        for (String h : headers) {
            table.addHeaderCell(
                    new Cell()
                            .setBackgroundColor(COLOR_TABLE_HEADER)
                            .setBorder(Border.NO_BORDER)
                            .setPadding(6)
                            .add(new Paragraph(h)
                                    .setFontSize(8)
                                    .setBold()
                                    .setFontColor(ColorConstants.WHITE)
                                    .setTextAlignment(TextAlignment.CENTER)));
        }

        // Data rows
        boolean alternate = false;
        for (InvoiceLine line : lines) {
            DeviceRgb rowBg = alternate
                    ? new DeviceRgb(248, 248, 255)
                    : (DeviceRgb) ColorConstants.WHITE;
            alternate = !alternate;

            addLineCell(table, line.getLineId(), rowBg,
                    TextAlignment.CENTER);
            addLineCell(table, line.getItemName(), rowBg,
                    TextAlignment.LEFT);
            addLineCell(table,
                    line.getQuantity().stripTrailingZeros()
                            .toPlainString(), rowBg,
                    TextAlignment.RIGHT);
            addLineCell(table, line.getUnitCode(), rowBg,
                    TextAlignment.CENTER);
            addLineCell(table,
                    formatAmount(line.getUnitPrice()), rowBg,
                    TextAlignment.RIGHT);
            addLineCell(table,
                    line.getVatCategoryCode() + " " +
                            (line.getVatRate() != null
                                    ? line.getVatRate().stripTrailingZeros()
                                    .toPlainString() + "%" : ""),
                    rowBg, TextAlignment.CENTER);
            addLineCell(table,
                    formatAmount(line.getLineNetAmount()), rowBg,
                    TextAlignment.RIGHT);
        }

        doc.add(table);

        // Currency note
        doc.add(new Paragraph("All amounts in " + currency)
                .setFontSize(7)
                .setFontColor(COLOR_TEXT_LIGHT)
                .setMarginBottom(12));
    }

    private void addLineCell(Table table, String value,
                             DeviceRgb bg, TextAlignment align) {
        table.addCell(new Cell()
                .setBackgroundColor(bg)
                .setBorder(Border.NO_BORDER)
                .setBorderBottom(
                        new SolidBorder(COLOR_SECONDARY, 0.5f))
                .setPadding(5)
                .add(new Paragraph(value != null ? value : "")
                        .setFontSize(8)
                        .setTextAlignment(align)));
    }

    // ── Totals ────────────────────────────────────────────────────

    private void addTotals(Document doc, Invoice invoice) {
        Table totals = new Table(
                UnitValue.createPercentArray(new float[]{60, 40}))
                .setWidth(UnitValue.createPercentValue(100))
                .setMarginBottom(16);

        // Left: notes
        Cell notesCell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPaddingRight(20);

        if (invoice.getInvoiceNote() != null) {
            notesCell.add(new Paragraph("Notes")
                    .setFontSize(8)
                    .setBold()
                    .setFontColor(COLOR_TEXT_LIGHT));
            notesCell.add(new Paragraph(invoice.getInvoiceNote())
                    .setFontSize(9)
                    .setFontColor(ColorConstants.BLACK));
        }

        if (invoice.getPaymentTerms() != null) {
            notesCell.add(new Paragraph("Payment Terms")
                    .setFontSize(8)
                    .setBold()
                    .setFontColor(COLOR_TEXT_LIGHT)
                    .setMarginTop(8));
            notesCell.add(new Paragraph(invoice.getPaymentTerms())
                    .setFontSize(9));
        }

        totals.addCell(notesCell);

        // Right: amounts summary
        Cell amountsCell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setBackgroundColor(COLOR_SECONDARY)
                .setPadding(12);

        addTotalRow(amountsCell, "Subtotal (excl. VAT)",
                invoice.getTotalAmountWithoutTax(),
                invoice.getCurrencyCode(), false);
        addTotalRow(amountsCell, "VAT Amount",
                invoice.getTotalTaxAmount(),
                invoice.getCurrencyCode(), false);

        // Separator
        amountsCell.add(new LineSeparator(
                new com.itextpdf.kernel.pdf.canvas.draw
                        .SolidLine(0.5f))
                .setMarginTop(4)
                .setMarginBottom(4));

        addTotalRow(amountsCell, "TOTAL (incl. VAT)",
                invoice.getTotalAmountWithTax(),
                invoice.getCurrencyCode(), true);

        if (invoice.getAmountDueForPayment() != null &&
                invoice.getAmountDueForPayment()
                        .compareTo(invoice.getTotalAmountWithTax()) != 0) {
            addTotalRow(amountsCell, "Amount Due",
                    invoice.getAmountDueForPayment(),
                    invoice.getCurrencyCode(), true);
        }

        totals.addCell(amountsCell);
        doc.add(totals);
    }

    private void addTotalRow(Cell cell, String label,
                             BigDecimal amount, String currency,
                             boolean bold) {
        Table row = new Table(
                UnitValue.createPercentArray(new float[]{55, 45}))
                .setWidth(UnitValue.createPercentValue(100));

        Paragraph labelP = new Paragraph(label)
                .setFontSize(9)
                .setFontColor(bold ? COLOR_PRIMARY
                        : COLOR_TEXT_LIGHT);
        if (bold) labelP.setBold();

        Paragraph valueP = new Paragraph(
                formatAmount(amount) + " " + currency)
                .setFontSize(bold ? 11 : 9)
                .setTextAlignment(TextAlignment.RIGHT)
                .setFontColor(bold ? COLOR_PRIMARY
                        : ColorConstants.BLACK);
        if (bold) valueP.setBold();

        row.addCell(new Cell().setBorder(Border.NO_BORDER)
                .add(labelP));
        row.addCell(new Cell().setBorder(Border.NO_BORDER)
                .add(valueP));

        cell.add(row);
    }

    // ── QR code + footer ──────────────────────────────────────────

    private void addQrAndFooter(
            Document doc,
            Invoice invoice,
            byte[] qrPngBytes) {

        Table footer = new Table(
                UnitValue.createPercentArray(new float[]{30, 70}))
                .setWidth(UnitValue.createPercentValue(100));

        // QR code
        Cell qrCell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPadding(8)
                .setHorizontalAlignment(HorizontalAlignment.CENTER);

        if (qrPngBytes != null && qrPngBytes.length > 0) {
            try {
                Image qrImage = new Image(
                        ImageDataFactory.create(qrPngBytes))
                        .setWidth(100)
                        .setHeight(100)
                        .setHorizontalAlignment(
                                HorizontalAlignment.CENTER);
                qrCell.add(qrImage);
                qrCell.add(new Paragraph("Scan to verify")
                        .setFontSize(7)
                        .setFontColor(COLOR_TEXT_LIGHT)
                        .setTextAlignment(TextAlignment.CENTER));
            } catch (Exception e) {
                log.warn("Could not embed QR image: {}", e.getMessage());
                qrCell.add(new Paragraph("QR unavailable")
                        .setFontSize(8));
            }
        }

        footer.addCell(qrCell);

        // Footer text
        Cell footerText = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPadding(8)
                .setVerticalAlignment(
                        com.itextpdf.layout.properties
                                .VerticalAlignment.MIDDLE);

        footerText.add(new Paragraph(
                "This invoice has been digitally signed and " +
                        "submitted to the Oman Tax Authority (OTA) " +
                        "via the Peppol network in compliance with " +
                        "the PINT-OM e-invoicing mandate.")
                .setFontSize(8)
                .setFontColor(COLOR_TEXT_LIGHT));

        if (invoice.getInvoiceUuidV5() != null) {
            footerText.add(new Paragraph(
                    "Invoice UUID: " + invoice.getInvoiceUuidV5())
                    .setFontSize(7)
                    .setFontColor(COLOR_TEXT_LIGHT)
                    .setMarginTop(6));
        }

        footerText.add(new Paragraph(
                "Powered by Fawtara — Baramej Technology LLC")
                .setFontSize(7)
                .setFontColor(COLOR_TEXT_LIGHT)
                .setMarginTop(4));

        footer.addCell(footerText);
        doc.add(footer);
    }

    // ── Helpers ───────────────────────────────────────────────────

    private String formatAmount(BigDecimal amount) {
        if (amount == null) return "0.000";
        return String.format("%,.3f", amount);
    }
}