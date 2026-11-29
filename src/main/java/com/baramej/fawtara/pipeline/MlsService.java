package com.baramej.fawtara.pipeline;

import com.baramej.fawtara.domain.*;
import com.baramej.fawtara.domain.TransmissionEnums.*;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceFinding;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.peppol.MlsDocument;
import com.baramej.fawtara.peppol.MlsParser;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.repository.TransmissionRepository;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.storage.MinioService;
import com.baramej.fawtara.webhook.OdooWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.w3c.dom.Element;

import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.StringWriter;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Processes an incoming MLS (from C3 for an invoice, from C5 for a TDD).
 * Idempotent: the same MLS (SBDH id) is processed once; the first MLS for a
 * transmission decides its outcome.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MlsService {

    private static final Set<String> CODES = Set.of("AP", "AB", "RE");
    private static final Pattern RULE = Pattern.compile("^\\s*\\[([^\\]]+)\\]\\s*(.*)$", Pattern.DOTALL);

    private final MlsParser parser;
    private final TransmissionRepository transmissionRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceLifecycleService lifecycle;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final MinioService minioService;
    private final OdooWebhookService odooWebhookService;
    private final com.baramej.fawtara.repository.ReceivedDocumentRepository receivedRepository;
    private final com.baramej.fawtara.inbound.ReceivedPushService receivedPush;


    /**
     * @param root            ApplicationResponse element
     * @param mlsSbdhId       SBDH InstanceIdentifier of the MLS message itself
     * @param senderAp        sender AP seat id (cert CN), e.g. POP000005
     * @param senderParticipant SBDH sender, scheme::value
     */
    public void onMlsReceived(Element root, String mlsSbdhId, String senderAp, String senderParticipant) {
        MlsDocument mls = parser.parse(root);
        log.info("MLS received — code: {}, references: {}, from AP: {}, lines: {}",
                mls.responseCode(), mls.referencedId(), senderAp, mls.lines().size());

        String inboundId = mlsSbdhId != null && !mlsSbdhId.isBlank() ? mlsSbdhId : UUID.randomUUID().toString();
        if (transmissionRepository.findByTransmissionId(inboundId).isPresent()) {
            log.info("MLS {} already processed — ignored", inboundId);
            return;
        }

        Optional<Transmission> origOpt = mls.referencedId() == null ? Optional.empty()
                : transmissionRepository.findByTransmissionId(mls.referencedId());
        String invoiceUuid = origOpt.map(Transmission::getInvoiceUuid).orElse(null);
        String vatin = invoiceUuid == null ? null
                : invoiceRepository.findByInvoiceUuid(invoiceUuid).map(Invoice::getCompanyVatin).orElse(null);

        // ── 1. Record the inbound MLS (always, for audit) ──
        String payloadKey = null;
        try {
            payloadKey = minioService.uploadMls(vatin, inboundId, toXml(root));
        } catch (Exception e) {
            log.warn("MLS raw XML not stored — {}: {}", inboundId, e.getMessage());
        }
        transmissionRepository.save(Transmission.builder()
                .transmissionId(inboundId)
                .invoiceUuid(invoiceUuid)
                .receivedUuid(origOpt.map(Transmission::getReceivedUuid).orElse(null))
                .clientId(origOpt.map(Transmission::getClientId).orElse(null))
                .environment(origOpt.map(Transmission::getEnvironment).orElse(null))
                .direction(Direction.INBOUND.name())
                .docKind(DocKind.MLS.name())
                .senderId(senderParticipant)
                .counterpartAp(senderAp)
                .status(TxStatus.RECEIVED.name())
                .mlsCode(CODES.contains(mls.responseCode()) ? mls.responseCode() : null)
                .mlsId(mls.mlsId())
                .mlsReceivedAt(LocalDateTime.now())
                .payloadKey(payloadKey)
                .errorDetail(origOpt.isEmpty() ? "Unmatched MLS — references " + mls.referencedId() : null)
                .build());

        if (origOpt.isEmpty()) {
            log.warn("MLS references unknown transmission {} — stored as unmatched", mls.referencedId());
            return;
        }
        if (!CODES.contains(mls.responseCode())) {
            log.warn("MLS with unknown ResponseCode '{}' for transmission {}", mls.responseCode(), mls.referencedId());
            return;
        }

        // ── 2. Apply to the original transmission (first MLS wins) ──
        Transmission orig = origOpt.get();
        if (orig.getMlsCode() != null) {
            log.info("Transmission {} already has MLS {} — later MLS {} recorded only",
                    orig.getTransmissionId(), orig.getMlsCode(), mls.responseCode());
            return;
        }
        orig.setMlsCode(mls.responseCode());
        orig.setMlsId(mls.mlsId());
        orig.setMlsReceivedAt(LocalDateTime.now());
        orig.setCounterpartAp(senderAp);
        transmissionRepository.save(orig);

        // MLS for a transmission that belongs to a RECEIVED document (our role-02 TDD)
        if (orig.getReceivedUuid() != null) {
            String rUuid = orig.getReceivedUuid();
            if ("RE".equals(mls.responseCode())) {
                lifecycle.replaceFindings(rUuid, FindingEnums.Source.MLS_C5, toFindings(mls, orig.getTransmissionId()));
            }
            receivedRepository.findByReceivedUuid(rUuid).ifPresent(rd -> {
                if ("TDD".equals(orig.getDocKind())) {
                    rd.setTaxStatus(mls.responseCode());
                    if (Boolean.TRUE.equals(rd.getIsImport())) {
                        rd.setImportStatus("RE".equals(mls.responseCode()) ? "ACTION_REQUIRED" : "REPORTED");
                    }
                    receivedRepository.save(rd);
                }
            });
            lifecycle.note(rUuid, "TDD_MLS", "mls:" + senderAp, "C5 MLS " + mls.responseCode()
                    + " for role-02 TDD " + orig.getTransmissionId());
            receivedPush.notifyUpdated(rUuid, "received.tax_status");
            return;
        }

        boolean isTdd = DocKind.TDD.name().equals(orig.getDocKind());
        String code = mls.responseCode();
        String actor = "mls:" + (senderAp != null ? senderAp : "?");
        String detail = (isTdd ? "C5" : "C3") + " MLS " + code + " for transmission " + orig.getTransmissionId()
                + (mls.description() != null ? " — " + mls.description() : "");

        if ("RE".equals(code)) {
            lifecycle.replaceFindings(invoiceUuid,
                    isTdd ? FindingEnums.Source.MLS_C5 : FindingEnums.Source.MLS_C3,
                    toFindings(mls, orig.getTransmissionId()));
        }

        // ── 3. Outcome ──
        if (isTdd) {
            if ("D".equals(orig.getTddType())) {
                lifecycle.note(invoiceUuid, "TDD_DISREGARD_MLS", actor, detail);
            } else {
                lifecycle.updateTax(invoiceUuid, TaxStatus.valueOf(code), actor, detail);
            }
        } else {
            lifecycle.updateDelivery(invoiceUuid, DeliveryStatus.valueOf(code), actor, detail);
            if ("RE".equals(code)) scheduleDisregard(invoiceUuid);
        }

        odooWebhookService.pushStatusUpdate(invoiceUuid, null, null, null);
    }

    /** SA §5.6 — negative MLS from C3 → Disregard the Submit TDD at C5. */
    private void scheduleDisregard(String invoiceUuid) {
        Invoice inv = invoiceRepository.findByInvoiceUuid(invoiceUuid).orElse(null);
        if (inv == null) return;
        TaxStatus t = TaxStatus.valueOf(inv.getTaxStatus());
        if (t == TaxStatus.TDD_SENT || t == TaxStatus.AP || t == TaxStatus.AB) {
            transactionTemplate.executeWithoutResult(tx ->
                    outboxService.enqueue(invoiceUuid, Topics.TDD_TRANSMIT, inv.getCompanyVatin(),
                            Topics.tddPayload(invoiceUuid, "D")));
            lifecycle.note(invoiceUuid, "TDD_DISREGARD_SCHEDULED", "system",
                    "Invoice rejected by receiver AP — Disregard TDD scheduled");
        } else {
            lifecycle.note(invoiceUuid, "TDD_NOT_SENT", "system",
                    "Invoice rejected by receiver AP before TDD submission — Submit TDD suppressed");
        }
    }

    private List<InvoiceFinding> toFindings(MlsDocument mls, String transmissionId) {
        List<InvoiceFinding> out = new ArrayList<>();
        for (MlsDocument.Line l : mls.lines()) {
            String ruleId = l.statusReasonCode();
            String msg = l.description() != null ? l.description() : "(no description)";
            Matcher m = RULE.matcher(msg);
            if (m.matches()) { ruleId = m.group(1); msg = m.group(2); }
            out.add(InvoiceFinding.builder()
                    .severity(FindingEnums.Severity.ERROR.name())
                    .ruleId(ruleId)
                    .statusReasonCode(l.statusReasonCode())
                    .message(msg)
                    .location(l.lineId() != null && !"NA".equals(l.lineId()) ? "line " + l.lineId() : null)
                    .transmissionId(transmissionId)
                    .build());
        }
        if (out.isEmpty()) {
            out.add(InvoiceFinding.builder()
                    .severity(FindingEnums.Severity.ERROR.name())
                    .ruleId("MLS_RE")
                    .message(mls.description() != null ? mls.description() : "Rejected by receiving AP (no reason lines)")
                    .transmissionId(transmissionId)
                    .build());
        }
        return out;
    }

    private static String toXml(Element e) throws Exception {
        StringWriter sw = new StringWriter();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(e), new StreamResult(sw));
        return sw.toString();
    }
}