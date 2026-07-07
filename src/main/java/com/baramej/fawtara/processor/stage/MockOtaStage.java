package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Stage 8 — Mock OTA submission.
 */
@Component
@Slf4j
public class MockOtaStage {

    public void execute(ProcessingContext ctx) {

        var invoice = ctx.getInvoice();

        try {

            String datePart = LocalDateTime.now()
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd"));
            String randomPart = UUID.randomUUID()
                    .toString()
                    .substring(0, 8)
                    .toUpperCase();

            String clearanceId = "OTA-" + datePart + "-" + randomPart;

            ctx.setClearanceId(clearanceId);

            log.info("Mock OTA submission — uuid: {}, clearanceId: {}",
                    invoice.getInvoiceUuid(),
                    clearanceId);


        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("OTA_FAILED");
            ctx.setFailureReason("OTA submission failed: " + e.getMessage());
            log.error("OTA submission failed — uuid: {}",
                    invoice.getInvoiceUuid(), e);
        }
    }
}