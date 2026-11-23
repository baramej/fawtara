package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import com.baramej.fawtara.validation.OfficialValidator;
import com.baramej.fawtara.validation.OfficialValidator.Profile;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.stream.Collectors;

/**
 * Validates the built PINT invoice AND its TDD against the official rules.
 * BLOCKING: any fatal → SCHEMATRON_FAILED (no transmission). WARN: record only. OFF: skip.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OfficialValidationStage {

    private final OfficialValidator validator;

    @Value("${fawtara.validation.mode:BLOCKING}")
    private String mode;

    public void execute(ProcessingContext ctx) {
        if ("OFF".equalsIgnoreCase(mode)) return;

        var inv = ctx.getInvoice();
        String type = inv.getInvoiceTypeCode();
        Profile profile = ("389".equals(type) || "261".equals(type)) ? Profile.SELF_BILLING : Profile.BILLING;

        OfficialValidator.Result pint = validator.validate(profile, ctx.getUnsignedXml());
        ctx.setPintFindings(OfficialValidator.toInvoiceFindings(pint));

        OfficialValidator.Result tdd = null;
        if (ctx.getTddXml() != null) {
            tdd = validator.validate(Profile.TDD, ctx.getTddXml());
            ctx.setTddFindings(OfficialValidator.toInvoiceFindings(tdd));
        }

        long fatal = pint.fatalCount() + (tdd != null ? tdd.fatalCount() : 0);
        log.info("Official validation — invoice {}: {} {} fatal / {} warning, TDD {} fatal",
                inv.getInvoiceUuid(), profile, pint.fatalCount(),
                pint.findings().size() - pint.fatalCount(), tdd != null ? tdd.fatalCount() : 0);

        if (fatal > 0 && "BLOCKING".equalsIgnoreCase(mode)) {
            String rules = java.util.stream.Stream.concat(
                            pint.findings().stream(), tdd != null ? tdd.findings().stream() : java.util.stream.Stream.empty())
                    .filter(OfficialValidator.Finding::isFatal)
                    .map(OfficialValidator.Finding::ruleId)
                    .distinct()
                    .collect(Collectors.joining(", "));
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("SCHEMATRON_FAILED");
            ctx.setFailureReason(fatal + " official rule(s) failed: " + rules);
        } else {
            ctx.setSchematronPassed(fatal == 0);
        }
    }
}