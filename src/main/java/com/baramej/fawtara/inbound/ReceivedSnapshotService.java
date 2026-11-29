package com.baramej.fawtara.inbound;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.repository.InvoiceEventRepository;
import com.baramej.fawtara.repository.InvoiceFindingRepository;
import com.baramej.fawtara.repository.TransmissionRepository;
import com.baramej.fawtara.storage.MinioService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.ZoneOffset;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ReceivedSnapshotService {

    private final InvoiceFindingRepository findingRepository;
    private final InvoiceEventRepository eventRepository;
    private final TransmissionRepository transmissionRepository;
    private final MinioService minioService;
    private final MinioProperties minioProperties;

    /** What the client sees in lists / changes feed. */
    public Map<String, Object> summary(ReceivedDocument d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("receivedUuid", d.getReceivedUuid());
        m.put("clientId", d.getClientId());
        m.put("environment", d.getEnvironment());
        m.put("docKind", d.getDocKind());
        m.put("selfBilling", d.getSelfBilling());
        m.put("invoiceNumber", d.getInvoiceNumber());
        m.put("invoiceTypeCode", d.getInvoiceTypeCode());
        m.put("invoiceUuidV5", d.getInvoiceUuidV5());
        m.put("issueDate", s(d.getIssueDate()));
        m.put("currencyCode", d.getCurrencyCode());
        m.put("senderParticipant", d.getSenderParticipant());
        m.put("sellerVatin", d.getSellerVatin());
        m.put("sellerName", d.getSellerName());
        m.put("buyerVatin", d.getBuyerVatin());
        m.put("buyerName", d.getBuyerName());
        m.put("totalExclTax", d.getTotalExclTax());
        m.put("totalTax", d.getTotalTax());
        m.put("totalInclTax", d.getTotalInclTax());
        m.put("status", d.getStatus());
        m.put("deliveryChannel", d.getDeliveryChannel());
        m.put("deliveredAt", s(d.getDeliveredAt()));
        m.put("deliveryConfirmed", d.getDeliveryConfirmedAt() != null);
        m.put("deliveryRef", d.getDeliveryRef());
        m.put("mlsCode", d.getMlsCode());
        m.put("taxStatus", d.getTaxStatus());
        m.put("businessStatus", d.getBusinessStatus());
        m.put("businessReasonCode", d.getBusinessReasonCode());
        m.put("businessNote", d.getBusinessNote());
        m.put("source", d.getSource());
        m.put("isImport", Boolean.TRUE.equals(d.getIsImport()));
        m.put("importType", d.getImportType());
        m.put("importStatus", d.getImportStatus());
        m.put("sbNumber", d.getSbNumber());
        m.put("sbUuidV5", d.getSbUuidV5());
        m.put("sbTaxAmount", d.getSbTaxAmount());
        m.put("sbTotalInclTax", d.getSbTotalInclTax());
        m.put("receivedAt", s(d.getReceivedAt()));
        m.put("updatedAt", s(d.getUpdatedAt()));
        m.put("syncVersion", d.getUpdatedAt() == null ? 0 : d.getUpdatedAt().toInstant(ZoneOffset.UTC).toEpochMilli());
        return m;
    }

    /** Detail = summary + findings, timeline, transmissions. */
    public Map<String, Object> detail(ReceivedDocument d) {
        Map<String, Object> m = summary(d);
        m.put("errorDetail", d.getErrorDetail());
        m.put("findings", findingRepository.findByInvoiceUuidAndActiveTrueOrderByIdAsc(d.getReceivedUuid()).stream()
                .map(f -> {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("severity", f.getSeverity());
                    x.put("ruleId", f.getRuleId());
                    x.put("statusReasonCode", f.getStatusReasonCode());
                    x.put("message", f.getMessage());
                    return x;
                }).toList());
        m.put("events", eventRepository.findByInvoiceUuidOrderByIdAsc(d.getReceivedUuid()).stream()
                .map(e -> {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("type", e.getEventType());
                    x.put("actor", e.getActor());
                    x.put("detail", e.getDetail());
                    x.put("at", s(e.getCreatedAt()));
                    return x;
                }).toList());
        List<Transmission> txs = new ArrayList<>(transmissionRepository.findByReceivedUuid(d.getReceivedUuid()));
        txs.sort(Comparator.comparing(Transmission::getSentAt, Comparator.nullsFirst(Comparator.naturalOrder())));
        m.put("transmissions", txs.stream().map(t -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("transmissionId", t.getTransmissionId());
            x.put("direction", t.getDirection());
            x.put("docKind", t.getDocKind());
            x.put("tddType", t.getTddType());
            x.put("status", t.getStatus());
            x.put("mlsCode", t.getMlsCode());
            x.put("sentAt", s(t.getSentAt()));
            x.put("mlsReceivedAt", s(t.getMlsReceivedAt()));
            x.put("errorDetail", t.getErrorDetail());
            return x;
        }).toList());
        return m;
    }

    /** Baramej admin view — amounts and status only, no parties' names, no lines, no XML. */
    public Map<String, Object> adminMeta(ReceivedDocument d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("receivedUuid", d.getReceivedUuid());
        m.put("clientId", d.getClientId());
        m.put("environment", d.getEnvironment());
        m.put("docKind", d.getDocKind());
        m.put("senderParticipant", d.getSenderParticipant());
        m.put("currencyCode", d.getCurrencyCode());
        m.put("totalInclTax", d.getTotalInclTax());
        m.put("status", d.getStatus());
        m.put("deliveryChannel", d.getDeliveryChannel());
        m.put("deliveryConfirmed", d.getDeliveryConfirmedAt() != null);
        m.put("deliveryAttempts", d.getDeliveryAttempts());
        m.put("lastPushError", d.getLastPushError());
        m.put("mlsCode", d.getMlsCode());
        m.put("taxStatus", d.getTaxStatus());
        m.put("businessStatus", d.getBusinessStatus());
        m.put("receivedAt", s(d.getReceivedAt()));
        m.put("isImport", Boolean.TRUE.equals(d.getIsImport()));
        m.put("importStatus", d.getImportStatus());
        return m;
    }

    /** Body of a push to the client (webhook / Odoo). */
    public Map<String, Object> pushPayload(ReceivedDocument d, String event, boolean includeXml) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        m.put("payloadVersion", 1);
        m.put("deliveryId", UUID.randomUUID().toString());
        m.put("document", summary(d));
        if (includeXml && d.getPayloadKey() != null) {
            m.put("xmlBase64", Base64.getEncoder().encodeToString(
                    minioService.download(d.getPayloadKey(), minioProperties.getBucketXml())));
        }
        return m;
    }

    static String s(Object o) { return o == null ? null : o.toString(); }
}