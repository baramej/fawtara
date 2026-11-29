package com.baramej.fawtara.inbound;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.InvoiceEvent;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.InvoiceEventRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.repository.TransmissionRepository;
import com.baramej.fawtara.storage.MinioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Element;

import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Called inside the AS4 request (before the receipt is returned):
 * duplicate check → resolve client → store raw SBD + document → DB row → outbox.
 * Any exception propagates → phase4 returns an AS4 error → the sender retries. Nothing is lost.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InboundService {

    private final ReceivedDocumentRepository receivedRepository;
    private final ClientRepository clientRepository;
    private final TransmissionRepository transmissionRepository;
    private final InvoiceEventRepository eventRepository;
    private final MinioService minioService;
    private final OutboxService outboxService;
    private final PeppolProperties props;

    public record Incoming(String as4MessageId, String sbdhInstanceId,
                           String senderParticipant, String receiverParticipant,
                           String receiverScheme, String receiverValue,
                           String documentTypeId,
                           String senderAp, X509Certificate senderApCert,
                           String mlsToScheme, String mlsToParticipant, String mlsToSpid,
                           byte[] sbdBytes, Element businessDocument) {}

    @Transactional
    public String receive(Incoming in) throws Exception {
        if (in.sbdhInstanceId() != null) {
            var dup = receivedRepository.findBySbdhInstanceId(in.sbdhInstanceId());
            if (dup.isPresent()) {
                log.info("Inbound duplicate — SBDH {} already received as {}", in.sbdhInstanceId(),
                        dup.get().getReceivedUuid());
                return dup.get().getReceivedUuid();
            }
        }

        Client client = resolveClient(in.receiverValue());
        String receivedUuid = UUID.randomUUID().toString();
        String vatin = client != null ? client.getVatin() : "unknown";
        String xml = toXml(in.businessDocument());
        boolean creditNote = "CreditNote".equals(in.businessDocument().getLocalName());

        String docKey = minioService.uploadObject("received", vatin, receivedUuid + ".xml",
                xml.getBytes(StandardCharsets.UTF_8), "application/xml");
        String sbdKey = in.sbdBytes() == null ? null : minioService.uploadObject("received", vatin,
                receivedUuid + "-sbd.xml", in.sbdBytes(), "application/xml");

        ReceivedDocument d = receivedRepository.save(ReceivedDocument.builder()
                .receivedUuid(receivedUuid)
                .clientId(client != null ? client.getClientId() : null)
                .environment(props.isProductionNetwork() ? "PRODUCTION" : "SANDBOX")
                .sbdhInstanceId(in.sbdhInstanceId() != null ? in.sbdhInstanceId() : receivedUuid)
                .as4MessageId(in.as4MessageId())
                .senderParticipant(in.senderParticipant())
                .receiverParticipant(in.receiverParticipant())
                .receiverScheme(in.receiverScheme())
                .receiverValue(in.receiverValue())
                .documentTypeId(in.documentTypeId())
                .docKind(creditNote ? "CREDIT_NOTE" : "INVOICE")
                .selfBilling(in.documentTypeId() != null && in.documentTypeId().contains("selfbilling"))
                .senderAp(in.senderAp())
                .senderApCert(encode(in.senderApCert()))
                .mlsToScheme(in.mlsToScheme())
                .mlsToParticipant(in.mlsToParticipant())
                .mlsToSpid(in.mlsToSpid())
                .payloadKey(docKey)
                .sbdKey(sbdKey)
                .payloadSha256(sha256(xml))
                .build());

        transmissionRepository.save(Transmission.builder()
                .transmissionId(d.getSbdhInstanceId())
                .receivedUuid(receivedUuid)
                .clientId(d.getClientId())
                .environment(d.getEnvironment())
                .direction("INBOUND")
                .docKind(d.getDocKind())
                .senderId(in.senderParticipant())
                .receiverId(in.receiverParticipant())
                .counterpartAp(in.senderAp())
                .documentTypeId(in.documentTypeId())
                .as4MessageId(in.as4MessageId())
                .status("RECEIVED")
                .payloadKey(docKey)
                .payloadSha256(d.getPayloadSha256())
                .build());

        eventRepository.save(InvoiceEvent.builder()
                .invoiceUuid(receivedUuid).eventType("RECEIVED").toStatus("RECEIVED")
                .actor(in.senderAp() != null ? "as4:" + in.senderAp() : "as4")
                .detail("from " + in.senderParticipant() + " to " + in.receiverParticipant()
                        + (client == null ? " — receiver is NOT one of our clients" : ""))
                .build());

        outboxService.enqueue(receivedUuid, Topics.INBOUND_RECEIVED, vatin, receivedUuid);

        log.info("Inbound stored — {} {} for {} (client: {}), SBDH {}", d.getDocKind(), receivedUuid,
                in.receiverParticipant(), client != null ? client.getClientId() : "UNKNOWN", d.getSbdhInstanceId());
        return receivedUuid;
    }

    /** receiverValue "0248:OM1234567890" → active client with that VATIN. */
    private Client resolveClient(String receiverValue) {
        if (receiverValue == null) return null;
        String v = receiverValue.contains(":") ? receiverValue.substring(receiverValue.indexOf(':') + 1) : receiverValue;
        String vatin = v.toUpperCase();
        return clientRepository.findAll().stream()
                .filter(c -> vatin.equals(c.getVatin()) && "ACTIVE".equals(c.getStatus()))
                .findFirst().orElse(null);
    }

    private static String toXml(Element e) throws Exception {
        StringWriter sw = new StringWriter();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(e), new StreamResult(sw));
        return sw.toString();
    }

    private static String encode(X509Certificate c) {
        try { return c == null ? null : Base64.getEncoder().encodeToString(c.getEncoded()); }
        catch (Exception e) { return null; }
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { return null; }
    }
}