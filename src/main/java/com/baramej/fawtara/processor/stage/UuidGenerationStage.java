package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Stage 3 — Invoice UUID v5 generation.
 */
@Component
@Slf4j
public class UuidGenerationStage {

    private static final UUID PINT_OM_NAMESPACE =
            UUID.fromString("e0bc4ac8-b025-46e5-a76d-0c893fc3027e");

    public void execute(ProcessingContext ctx) {

        var invoice = ctx.getInvoice();

        try {
            // Build the input string
            // Fields separated
            String inputString = String.join(" ",
                    "0248",                                          // schemeID fixed
                    trim(invoice.getSellerVatin()),                  // IBT-034
                    trim(invoice.getInvoiceTypeCode()),              // IBT-003
                    trim(invoice.getInvoiceNumber()),                // IBT-001
                    trim(invoice.getIssueDate().toString()),         // IBT-002
                    trim(invoice.getTotalTaxAmount().toPlainString()) // IBT-110
            );

            log.debug("UUID v5 input string: '{}'", inputString);


            UUID invoiceUuidV5 = generateUuidV5(PINT_OM_NAMESPACE, inputString);

            ctx.setInvoiceUuidV5(invoiceUuidV5.toString());

            log.info("UUID v5 generated — uuid: {}, uuidV5: {}",
                    invoice.getInvoiceUuid(),
                    invoiceUuidV5);

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("PROCESSING_FAILED");
            ctx.setFailureReason("UUID v5 generation failed: " + e.getMessage());
            log.error("UUID v5 generation failed — uuid: {}",
                    invoice.getInvoiceUuid(), e);
        }
    }


    private UUID generateUuidV5(UUID namespace, String name) {
        try {
            java.security.MessageDigest sha1 =
                    java.security.MessageDigest.getInstance("SHA-1");

            byte[] namespaceBytes = toBytes(namespace);
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);

            sha1.update(namespaceBytes);
            sha1.update(nameBytes);

            byte[] hash = sha1.digest();

            hash[6] &= 0x0f;
            hash[6] |= 0x50;

            hash[8] &= 0x3f;
            hash[8] |= 0x80;

            long msb = 0;
            long lsb = 0;
            for (int i = 0; i < 8; i++) {
                msb = (msb << 8) | (hash[i] & 0xff);
            }
            for (int i = 8; i < 16; i++) {
                lsb = (lsb << 8) | (hash[i] & 0xff);
            }

            return new UUID(msb, lsb);

        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-1 not available", e);
        }
    }

    private byte[] toBytes(UUID uuid) {
        byte[] bytes = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i]     = (byte) (msb >>> (56 - i * 8));
            bytes[i + 8] = (byte) (lsb >>> (56 - i * 8));
        }
        return bytes;
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}