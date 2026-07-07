package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.processor.ProcessingContext;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;

/**
 * Stage 7 QR Code Generation.
 *
 * Generates the mandatory QR code that must appear on every
 */
@Component
@Slf4j
public class QrCodeStage {

    // QR image dimensions in pixels
    private static final int QR_SIZE = 300;

    // Maximum base64 length enforced by OTA spec
    private static final int MAX_BASE64_LENGTH = 700;

    public void execute(ProcessingContext ctx) {

        Invoice inv = ctx.getInvoice();

        try {
            // ── Step 1 — Determine invoice type code for QR
            // 01 = full or simplified PINT invoice (B2C standard)
            // 02 = profit margin invoice
            // For now all standard invoices use 01
            // Profit margin support can be added when needed
            String qrInvoiceType = "01";

            // ── Step 2 — Collect the 8 mandatory TLV fields
            String qrVersion    = "1.0";
            String sellerName   = inv.getSellerName();
            String sellerVatin  = inv.getSellerVatin();
            String issueDate    = inv.getIssueDate().toString(); // YYYY-MM-DD
            String issueTime    = inv.getIssueTime() != null
                    ? inv.getIssueTime() : "00:00:00";
            String totalWithVat = String.format("%.3f",
                    inv.getTotalAmountWithTax());
            String vatTotal     = String.format("%.3f",
                    inv.getTotalTaxAmount());

            // Step  Build TLV byte array ─────────────────────
            ByteArrayOutputStream tlvStream = new ByteArrayOutputStream();

            // Tag 1 QR Version (3 bytes fixed length per spec)
            writeTlvField(tlvStream, (byte) 0x01, qrVersion);

            // Tag 2  Invoice Type (2 bytes fixed length per spec)
            writeTlvField(tlvStream, (byte) 0x02, qrInvoiceType);

            // Tag 3  Seller Name (variable length)
            writeTlvField(tlvStream, (byte) 0x03, sellerName);

            // Tag 4 Seller VATIN (12 bytes fixed per spec)
            writeTlvField(tlvStream, (byte) 0x04, sellerVatin);

            // Tag 5 Issue Date (10 bytes fixed per spec: YYYY-MM-DD)
            writeTlvField(tlvStream, (byte) 0x05, issueDate);

            // Tag 6 Issue Time (8 bytes fixed per spec: HH:MM:SS)
            writeTlvField(tlvStream, (byte) 0x06, issueTime);

            // Tag 7 Total amount with VAT (variable length)
            writeTlvField(tlvStream, (byte) 0x07, totalWithVat);

            // Tag 8 VAT total (variable length)
            writeTlvField(tlvStream, (byte) 0x08, vatTotal);

            // Tag 9 Seller UUID (B2C only  IBR-173-OM)
            // Required when buyerVatin = 997770000099
            if ("997770000099".equals(inv.getBuyerVatin())
                    && inv.getSellerUuid() != null) {
                writeTlvField(tlvStream, (byte) 0x09, inv.getSellerUuid());
            }

            byte[] tlvBytes = tlvStream.toByteArray();

            //  Step 4  Base64 encode
            String tlvBase64 = Base64.getEncoder()
                    .encodeToString(tlvBytes);

            // Enforce OTA max length
            if (tlvBase64.length() > MAX_BASE64_LENGTH) {
                throw new RuntimeException(
                        "QR TLV base64 exceeds 700 char limit: "
                                + tlvBase64.length() + " chars. "
                                + "Seller name may be too long.");
            }

            log.debug("QR TLV base64 ({} chars): {}",
                    tlvBase64.length(), tlvBase64);

            //  Step 5  Generate QR PNG via ZXing
            String qrPngBase64 = generateQrPng(tlvBase64);

            // Store both in context
            ctx.setQrTlvBase64(tlvBase64);
            ctx.setQrCodeBase64(qrPngBase64);

            log.info("QR code generated — uuid: {}, " +
                            "tlv length: {} chars, png base64 length: {} chars",
                    inv.getInvoiceUuid(),
                    tlvBase64.length(),
                    qrPngBase64.length());

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("QR_GENERATION_FAILED");
            ctx.setFailureReason("QR code generation failed: "
                    + e.getMessage());
            log.error("QR code generation failed — uuid: {}",
                    inv.getInvoiceUuid(), e);
        }
    }

    //  TLV field writer

    private void writeTlvField(ByteArrayOutputStream stream,
                               byte tag, String value) throws IOException {

        byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);

        if (valueBytes.length > 255) {
            throw new IllegalArgumentException(
                    "TLV field value too long for tag "
                            + tag + ": " + valueBytes.length + " bytes");
        }

        stream.write(tag);
        stream.write((byte) valueBytes.length);
        stream.write(valueBytes);
    }

    //  QR PNG generation

    private String generateQrPng(String content)
            throws WriterException, IOException {

        Map<EncodeHintType, Object> hints =
                new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION,
                ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);

        QRCodeWriter writer = new QRCodeWriter();
        BitMatrix matrix = writer.encode(
                content,
                BarcodeFormat.QR_CODE,
                QR_SIZE,
                QR_SIZE,
                hints);

        ByteArrayOutputStream pngStream = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", pngStream);

        return Base64.getEncoder()
                .encodeToString(pngStream.toByteArray());
    }
}