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
@lombok.RequiredArgsConstructor
public class QrCodeStage {

    private final com.baramej.fawtara.qr.SellerUuidService sellerUuidService;

    // QR image dimensions in pixels
    private static final int QR_SIZE = 300;

    // Maximum base64 length enforced by OTA spec
    private static final int MAX_BASE64_LENGTH = 700;

    public void execute(ProcessingContext ctx) {
        Invoice inv = ctx.getInvoice();
        try {
            var fields = sellerUuidService.fieldsFor(inv);
            // B2C: Seller UUID already resolved (XML BTOM-004); others: computed for the QR only
            String sellerUuid = inv.getSellerUuid() != null && !inv.getSellerUuid().isBlank()
                    ? inv.getSellerUuid().trim()
                    : com.baramej.fawtara.qr.OmanQrCode.sellerUuid(fields);

            String tlvBase64 = com.baramej.fawtara.qr.OmanQrCode.tlvBase64(fields, sellerUuid);
            String qrPngBase64 = generateQrPng(tlvBase64);

            ctx.setQrTlvBase64(tlvBase64);
            ctx.setQrCodeBase64(qrPngBase64);

            log.info("QR v{} generated — uuid: {}, type: {}, sellerUuid: {}, tlv: {} chars",
                    fields.version(), inv.getInvoiceUuid(), fields.type(), sellerUuid, tlvBase64.length());

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("QR_GENERATION_FAILED");
            ctx.setFailureReason("QR code generation failed: " + e.getMessage());
            log.error("QR code generation failed — uuid: {}", inv.getInvoiceUuid(), e);
        }
    }

    //  TLV field writer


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