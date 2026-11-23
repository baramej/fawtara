package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import com.baramej.fawtara.tdd.TddBuilderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class TddStage {

    private final TddBuilderService tddBuilderService;
    private final com.baramej.fawtara.config.PeppolProperties peppolProperties;
    private final com.baramej.fawtara.repository.ClientRepository clientRepository;

    /** Client-specific Tax Authority id if configured, else environment default. */
    private String receivingPartyFor(com.baramej.fawtara.entity.Invoice invoice) {
        if (invoice.getClientId() != null) {
            String own = clientRepository.findByClientId(invoice.getClientId())
                    .map(com.baramej.fawtara.entity.Client::getTaxAuthorityId)
                    .orElse(null);
            if (own != null && !own.isBlank()) return own;
        }
        return peppolProperties.getTaxAuthorityId();
    }

    public void execute(ProcessingContext ctx) {
        String invoiceUuid = ctx.getInvoice().getInvoiceUuid();

        try {
            log.info("Building TDD — invoice uuid: {}, sellerUuid: {}",
                    invoiceUuid, ctx.getInvoice().getSellerUuid());

            String typeCode = ctx.getInvoice().getInvoiceTypeCode();
            boolean isSelfBilling = "389".equals(typeCode) || "261".equals(typeCode);

            TddBuilderService.TddResult result =
                    tddBuilderService.buildTdd(
                            ctx.getInvoice(),
                            ctx.getInvoiceUuidV5(),
                            ctx.getUnsignedXml(),
                            receivingPartyFor(ctx.getInvoice()),
                            TddBuilderService.REPORTER_ROLE_SENDER,
                            isSelfBilling);    // receivingPartyId — was incorrectly ctx.getUnsignedXml()

            ctx.setTddUuid(result.tddUuid());
            ctx.setTddXml(result.tddXml());

            log.info("TDD built — invoice uuid: {}, tdd uuid: {}, tdd length: {}",
                    invoiceUuid, result.tddUuid(), result.tddXml().length());

        } catch (Exception e) {
            log.error("TDD build failed — invoice uuid: {}, error: {} — pipeline continues",
                    invoiceUuid, e.getMessage(), e);
            ctx.setTddUuid(null);
            ctx.setTddXml(null);
        }
    }
}