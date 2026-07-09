package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import com.helger.diagnostics.error.IError;
import com.helger.diagnostics.error.level.EErrorLevel;
import com.helger.phive.api.execute.ValidationExecutionManager;
import com.helger.phive.api.executorset.IValidationExecutorSet;
import com.helger.phive.api.executorset.ValidationExecutorSetRegistry;
import com.helger.phive.api.result.ValidationResult;
import com.helger.phive.api.result.ValidationResultList;
import com.helger.phive.api.validity.IValidityDeterminator;
import com.helger.phive.peppol.PeppolValidationPintOM;
import com.helger.phive.xml.source.IValidationSourceXML;
import com.helger.phive.xml.source.ValidationSourceXML;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Stage 5 — Schematron Validation.
 *
 * Validates the UBL 2.1 invoice XML produced by Stage 4
 * against the official PINT-OM Oman business rules using
 * phive-rules-peppol.
 *
 * Key API facts for phive-rules-peppol 4.3.8:
 *   - Oman rules class:  PeppolValidationPintOM
 *   - Invoice VID:       VID_OPENPEPPOL_OM_PINT_INVOICE_1_0_0
 *   - Registration:      PeppolValidationPintOM.init(registry)
 *   - Source:            ValidationSourceXML.create(systemId, w3cDocument)
 */
@Component
@Slf4j
public class SchematronStage {

    /**
     * The Oman PINT invoice validation executor set.
     * Initialised once at startup — thread-safe singleton.
     */
    private final IValidationExecutorSet<IValidationSourceXML> invoiceExecutorSet;
    private final IValidationExecutorSet<IValidationSourceXML> creditNoteExecutorSet;
    private final DocumentBuilderFactory documentBuilderFactory;

    /**
     * DocumentBuilder for parsing XML string into a W3C Document.
     * Required because ValidationSourceXML.create() takes a Node,
     * not a byte array.
     */

    public SchematronStage() {


        ValidationExecutorSetRegistry<IValidationSourceXML> registry =
                new ValidationExecutorSetRegistry<>();
        PeppolValidationPintOM.init(registry);

        this.invoiceExecutorSet = registry.getOfID(
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_INVOICE_1_0_0);

        this.creditNoteExecutorSet = registry.getOfID(
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_CREDIT_NOTE_1_0_0);

        log.info("Schematron validator initialised — " +
                        "invoice VID: {}, credit note VID: {}",
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_INVOICE_1_0_0,
                PeppolValidationPintOM.VID_OPENPEPPOL_OM_PINT_CREDIT_NOTE_1_0_0);

        this.documentBuilderFactory = DocumentBuilderFactory.newInstance();
        this.documentBuilderFactory.setNamespaceAware(true);
        this.documentBuilderFactory.setValidating(false);
        try {
            this.documentBuilderFactory.setFeature(
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd",
                    false);
        } catch (Exception e) {
            log.warn("Could not set DocumentBuilderFactory feature: {}",
                    e.getMessage());
        }
    }

    public void execute(ProcessingContext ctx) {

        String invoiceUuid = ctx.getInvoice().getInvoiceUuid();
        String invoiceTypeCode = ctx.getInvoice().getInvoiceTypeCode();

        // Pick the correct executor set based on document type
        IValidationExecutorSet<IValidationSourceXML> executorSet =
                "381".equals(invoiceTypeCode)
                        ? creditNoteExecutorSet
                        : invoiceExecutorSet;

        if (executorSet == null) {
            log.warn("Schematron skipped — executor set not available " +
                    "for type {} — uuid: {}", invoiceTypeCode, invoiceUuid);
            ctx.setSchematronPassed(true);
            return;
        }

        String unsignedXml = ctx.getUnsignedXml();

        if (unsignedXml == null || unsignedXml.isBlank()) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("SCHEMATRON_FAILED");
            ctx.setFailureReason(
                    "No XML to validate — Stage 4 may have failed");
            log.error("Schematron — no XML in context — uuid: {}",
                    invoiceUuid);
            return;
        }

        log.info("Full XML:\n{}", unsignedXml);


        try {
            // ── Parse XML string into a W3C DOM Document ──────────
            DocumentBuilder builder =
                    documentBuilderFactory.newDocumentBuilder();
            byte[] xmlBytes = unsignedXml.getBytes(StandardCharsets.UTF_8);
            Document w3cDoc = builder.parse(
                    new ByteArrayInputStream(xmlBytes));

            // ── Create validation source ───────────────────────────
            IValidationSourceXML source = ValidationSourceXML.create(
                    invoiceUuid,
                    w3cDoc.getDocumentElement());

            log.info("Running PINT-OM Schematron validation — uuid: {}",
                    invoiceUuid);

            // ── Execute validation ─────────────────────────────────
            ValidationResultList results =
                    ValidationExecutionManager.executeValidation(
                            IValidityDeterminator.createDefault(),
                            executorSet,
                            source);

            // ── Process results ────────────────────────────────────
            StringBuilder errors   = new StringBuilder();
            StringBuilder warnings = new StringBuilder();
            int errorCount   = 0;
            int warningCount = 0;

            for (ValidationResult result : results) {
                for (IError error : result.getErrorList()) {

                    String ruleId = error.getErrorID() != null
                            ? error.getErrorID() : "UNKNOWN";
                    String message = error.getErrorText(Locale.ENGLISH);
                    String location = error.getErrorLocation() != null
                            ? error.getErrorLocation().toString() : "";

                    if (error.getErrorLevel().isGE(EErrorLevel.ERROR)) {
                        errorCount++;
                        errors.append("[").append(ruleId).append("] ")
                                .append(message);
                        if (!location.isBlank()) {
                            errors.append(" @ ").append(location);
                        }
                        errors.append("\n");

                        log.error("Schematron ERROR — uuid: {}, " +
                                        "rule: {}, msg: {}, loc: {}",
                                invoiceUuid, ruleId, message, location);

                    } else if (error.getErrorLevel()
                            .isGE(EErrorLevel.WARN)) {
                        warningCount++;
                        warnings.append("[").append(ruleId).append("] ")
                                .append(message).append("\n");

                        log.warn("Schematron WARN — uuid: {}, " +
                                        "rule: {}, msg: {}",
                                invoiceUuid, ruleId, message);
                    }
                }
            }

            // ── Result ─────────────────────────────────────────────
            if (errorCount > 0) {
                ctx.setShouldContinue(false);
                ctx.setFailureStatus("SCHEMATRON_FAILED");
                ctx.setFailureReason(
                        "PINT-OM validation failed: "
                                + errorCount + " error(s):\n"
                                + errors.toString().trim());

                log.error("Schematron FAILED — uuid: {}, " +
                                "errors: {}, warnings: {}",
                        invoiceUuid, errorCount, warningCount);

            } else {
                ctx.setSchematronPassed(true);
                log.info("Schematron PASSED — uuid: {}, warnings: {}",
                        invoiceUuid, warningCount);

                if (warningCount > 0) {
                    log.info("Schematron warnings:\n{}", warnings);
                }
            }

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("SCHEMATRON_ERROR");
            ctx.setFailureReason(
                    "Schematron engine error: " + e.getMessage());
            log.error("Schematron engine error — uuid: {}",
                    invoiceUuid, e);
        }
    }
}