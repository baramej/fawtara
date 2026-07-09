package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import com.baramej.fawtara.tdd.TddBuilderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Stage 4B — TDD (Tax Data Document) Generation.
 *
 * Runs after Stage 4 (XML building) in parallel conceptually.
 * In practice it runs sequentially here because the TDD
 * references the invoice UUID v5 from Stage 3.
 *
 * The TDD is submitted to C5 (OTA tax endpoint) via AS4.
 * Until the real certificate arrives, the TDD is built and
 * stored in MinIO but not transmitted.
 *
 * The TDD UUID (tddUuid) is stored in the invoice record
 * for tracing and potential resubmission.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class TddStage {

    private final TddBuilderService tddBuilderService;

    public void execute(ProcessingContext ctx) {
        String invoiceUuid = ctx.getInvoice().getInvoiceUuid();

        try {
            log.info("Building TDD — invoice uuid: {}", invoiceUuid);

            TddBuilderService.TddResult result =
                    tddBuilderService.buildTdd(
                            ctx.getInvoice(),
                            ctx.getInvoiceUuidV5());

            ctx.setTddUuid(result.tddUuid());
            ctx.setTddXml(result.tddXml());

            log.info("TDD built — invoice uuid: {}, " +
                            "tdd uuid: {}, tdd length: {}",
                    invoiceUuid,
                    result.tddUuid(),
                    result.tddXml().length());

        } catch (Exception e) {
            // TDD failure does not block invoice processing
            // Log error but allow pipeline to continue
            // The invoice can still be cleared even if TDD build fails
            // The TDD can be resubmitted separately
            log.error("TDD build failed — invoice uuid: {}, " +
                            "error: {} — pipeline continues",
                    invoiceUuid, e.getMessage(), e);

            // Store error in context for audit but do not stop pipeline
            ctx.setTddUuid(null);
            ctx.setTddXml(null);
        }
    }
}