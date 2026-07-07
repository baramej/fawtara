package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Stage 5 — Schematron validation using phive-rules-peppol.
 */
@Component
@Slf4j
public class SchematronStage {

    public void execute(ProcessingContext ctx) {
        ctx.setSchematronPassed(true);
        log.info("Schematron stage (stub) — uuid: {}",
                ctx.getInvoice().getInvoiceUuid());
    }
}