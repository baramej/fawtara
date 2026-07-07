package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Stage 6  XMLDSig enveloped signature using Apache Santuario.
 * RSA-SHA256, C14N canonicalisation, X.509 in KeyInfo.
 */
@Component
@Slf4j
public class XmlSigningStage {

    public void execute(ProcessingContext ctx) {
        ctx.setSignedXml(ctx.getUnsignedXml() + "<!-- STUB SIGNED -->");
        log.info("XML signing stage (stub) — uuid: {}",
                ctx.getInvoice().getInvoiceUuid());
    }
}