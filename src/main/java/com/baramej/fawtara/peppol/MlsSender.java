package com.baramej.fawtara.peppol;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.pipeline.TransientFailureException;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.phase4.crypto.IAS4CryptoFactory;
import com.helger.phase4.peppol.Phase4PeppolSender;
import com.helger.phase4.sender.EAS4UserMessageSendResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/** Sends a Peppol MLS (ApplicationResponse) for a document WE received as C3. */
@Component
@RequiredArgsConstructor
@Slf4j
public class MlsSender {

    private static final PeppolIdentifierFactory IDF = PeppolIdentifierFactory.INSTANCE;

    private final IAS4CryptoFactory cryptoFactory;
    private final PeppolProperties props;
    private final PeppolNetwork network;

    /** statusReasonCode: SV syntax, BV business rule, FD failure of delivery */
    public record MlsLine(String ruleId, String message, String statusReasonCode) {}

    public record Request(String ourScheme, String ourValue,          // SBDH receiver of the original doc
                          String referencedInstanceId,               // SBDH instance id of the original doc
                          String responseCode,                       // AP / AB / RE
                          List<MlsLine> lines,
                          String toPartyId,                          // sender AP seat id (cert CN)
                          X509Certificate senderApCert,
                          String mlsToScheme, String mlsToParticipant, String theirSpid) {}

    /** @return SBDH instance id of the MLS message sent */
    public String send(Request r) throws Exception {
        IParticipantIdentifier senderPid = IDF.createParticipantIdentifier(r.ourScheme(),
                r.ourValue() == null ? null : r.ourValue().toUpperCase());
        IParticipantIdentifier receiverPid = IDF.createParticipantIdentifier(r.mlsToScheme(), r.mlsToParticipant());
        if (senderPid == null || receiverPid == null) {
            throw new IllegalStateException("Invalid MLS participants — sender " + r.ourScheme() + "::" + r.ourValue()
                    + ", receiver " + r.mlsToScheme() + "::" + r.mlsToParticipant());
        }

        String mlsXml = buildMlsXml(r.referencedInstanceId(), props.getMlsValue(), r.theirSpid(),
                r.responseCode(), r.lines());
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        var mlsElement = dbf.newDocumentBuilder()
                .parse(new ByteArrayInputStream(mlsXml.getBytes(StandardCharsets.UTF_8)))
                .getDocumentElement();

        String override = props.getMlsEndpointOverride();
        boolean useOverride = override != null && !override.isBlank();
        String sbdhId = UUID.randomUUID().toString();

        var builder = Phase4PeppolSender.builder()
                .cryptoFactory(cryptoFactory)
                .senderParticipantID(senderPid)
                .receiverParticipantID(receiverPid)
                .documentTypeID(IDF.createDocumentTypeIdentifier("busdox-docid-qns",
                        "urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2"
                                + "::ApplicationResponse##urn:peppol:edec:mls:1.0::2.1"))
                .processID(IDF.createProcessIdentifier("cenbii-procid-ubl", "urn:peppol:edec:mls"))
                .senderPartyID(props.getApSeatId())
                .fromPartyIDType("urn:fdc:peppol.eu:2017:identifiers:ap")
                .toPartyIDType("urn:fdc:peppol.eu:2017:identifiers:ap")
                .toPartyID(r.toPartyId())
                .sbdhType("ApplicationResponse")
                .sbdhTypeVersion("2.1")
                .sbdhStandard("urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2")
                .sbdhInstanceIdentifier(sbdhId)
                .countryC1("OM")
                .payload(mlsElement)
                .checkReceiverAPCertificate(props.isCheckReceiverApCertificate());

        if (useOverride) builder.receiverEndpointDetails(r.senderApCert(), override);
        else             builder.smpClient(network.smpClient(receiverPid));

        log.info("Sending MLS {} for {} → {} ({})", r.responseCode(), r.referencedInstanceId(),
                r.mlsToParticipant(), useOverride ? override : "SMP lookup");

        EAS4UserMessageSendResult result = builder.sendMessageAndCheckForReceipt();
        if (!result.isSuccess()) {
            throw new TransientFailureException("MLS send failed: " + result);
        }
        return sbdhId;
    }

    // ── MLS XML (SCH-MLS-01..31) — unchanged from the Testbed-passed builder ──
    private String buildMlsXml(String instanceId, String ourSpid, String theirSpid,
                               String responseCode, List<MlsLine> lines) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String issueDate = now.toLocalDate().toString();
        String issueTime = String.format("%02d:%02d:%02dZ", now.getHour(), now.getMinute(), now.getSecond());

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<ubl:ApplicationResponse\n");
        sb.append("  xmlns:ubl=\"urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2\"\n");
        sb.append("  xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\"\n");
        sb.append("  xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\">\n");
        sb.append("  <cbc:CustomizationID>urn:peppol:edec:mls:1.0</cbc:CustomizationID>\n");
        sb.append("  <cbc:ProfileID>urn:peppol:edec:mls</cbc:ProfileID>\n");
        sb.append("  <cbc:ID>").append(UUID.randomUUID()).append("</cbc:ID>\n");
        sb.append("  <cbc:IssueDate>").append(issueDate).append("</cbc:IssueDate>\n");
        sb.append("  <cbc:IssueTime>").append(issueTime).append("</cbc:IssueTime>\n");
        sb.append("  <cac:SenderParty>\n");
        sb.append("    <cbc:EndpointID schemeID=\"0242\">").append(esc(ourSpid)).append("</cbc:EndpointID>\n");
        sb.append("  </cac:SenderParty>\n");
        sb.append("  <cac:ReceiverParty>\n");
        sb.append("    <cbc:EndpointID schemeID=\"0242\">").append(esc(theirSpid)).append("</cbc:EndpointID>\n");
        sb.append("  </cac:ReceiverParty>\n");
        sb.append("  <cac:DocumentResponse>\n");
        sb.append("    <cac:Response>\n");
        sb.append("      <cbc:ResponseCode>").append(responseCode).append("</cbc:ResponseCode>\n");
        if ("RE".equals(responseCode)) {
            sb.append("      <cbc:Description>Rejected</cbc:Description>\n");
        }
        sb.append("    </cac:Response>\n");
        sb.append("    <cac:DocumentReference>\n");
        sb.append("      <cbc:ID>").append(esc(instanceId)).append("</cbc:ID>\n");
        sb.append("    </cac:DocumentReference>\n");
        if ("RE".equals(responseCode) && lines != null) {
            for (MlsLine l : lines) {
                sb.append("    <cac:LineResponse>\n");
                sb.append("      <cac:LineReference>\n");
                sb.append("        <cbc:LineID>NA</cbc:LineID>\n");
                sb.append("      </cac:LineReference>\n");
                sb.append("      <cac:Response>\n");
                sb.append("        <cbc:Description>[").append(esc(l.ruleId())).append("] ")
                        .append(esc(l.message())).append("</cbc:Description>\n");
                sb.append("        <cac:Status>\n");
                sb.append("          <cbc:StatusReasonCode>").append(esc(l.statusReasonCode()))
                        .append("</cbc:StatusReasonCode>\n");
                sb.append("        </cac:Status>\n");
                sb.append("      </cac:Response>\n");
                sb.append("    </cac:LineResponse>\n");
            }
        }
        sb.append("  </cac:DocumentResponse>\n");
        sb.append("</ubl:ApplicationResponse>\n");
        return sb.toString();
    }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}