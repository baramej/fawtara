package com.baramej.fawtara.service;

import com.baramej.fawtara.entity.InvoiceEvent;
import com.baramej.fawtara.entity.InvoiceFinding;
import com.baramej.fawtara.entity.Transmission;
import com.baramej.fawtara.repository.InvoiceEventRepository;
import com.baramej.fawtara.repository.InvoiceFindingRepository;
import com.baramej.fawtara.repository.TransmissionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Read model for an invoice's findings / events / transmissions.
 * Shared by the Odoo webhook payload and GET /invoice/{uuid}/timeline.
 * Never exposes document payloads — metadata only.
 */
@Service
@RequiredArgsConstructor
public class InvoiceTimelineService {

    private static final int MAX_EVENTS = 100;

    private final InvoiceFindingRepository findingRepository;
    private final InvoiceEventRepository eventRepository;
    private final TransmissionRepository transmissionRepository;

    public List<Map<String, Object>> findings(String invoiceUuid) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (InvoiceFinding f : findingRepository.findByInvoiceUuidAndActiveTrueOrderByIdAsc(invoiceUuid)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", f.getSource());
            m.put("severity", f.getSeverity());
            m.put("ruleId", f.getRuleId());
            m.put("statusReasonCode", f.getStatusReasonCode());
            m.put("message", f.getMessage());
            m.put("location", f.getLocation());
            m.put("transmissionId", f.getTransmissionId());
            m.put("createdAt", str(f.getCreatedAt()));
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> events(String invoiceUuid) {
        List<InvoiceEvent> all = eventRepository.findByInvoiceUuidOrderByCreatedAtAsc(invoiceUuid);
        List<InvoiceEvent> recent = all.size() > MAX_EVENTS ? all.subList(all.size() - MAX_EVENTS, all.size()) : all;
        List<Map<String, Object>> out = new ArrayList<>();
        for (InvoiceEvent e : recent) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("eventType", e.getEventType());
            m.put("fromStatus", e.getFromStatus());
            m.put("toStatus", e.getToStatus());
            m.put("actor", e.getActor());
            m.put("detail", e.getDetail());
            m.put("createdAt", str(e.getCreatedAt()));
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> transmissions(String invoiceUuid) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Transmission t : transmissionRepository.findByInvoiceUuidOrderByCreatedAtAsc(invoiceUuid)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("transmissionId", t.getTransmissionId());
            m.put("direction", t.getDirection());
            m.put("docKind", t.getDocKind());
            m.put("tddType", t.getTddType());
            m.put("attempt", t.getAttempt());
            m.put("status", t.getStatus());
            m.put("senderId", t.getSenderId());
            m.put("receiverId", t.getReceiverId());
            m.put("counterpartAp", t.getCounterpartAp());
            m.put("mlsCode", t.getMlsCode());
            m.put("sentAt", str(t.getSentAt()));
            m.put("mlsDueAt", str(t.getMlsDueAt()));
            m.put("mlsReceivedAt", str(t.getMlsReceivedAt()));
            m.put("errorDetail", t.getErrorDetail());
            m.put("createdAt", str(t.getCreatedAt()));
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> timeline(String invoiceUuid) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("invoiceUuid", invoiceUuid);
        m.put("findings", findings(invoiceUuid));
        m.put("transmissions", transmissions(invoiceUuid));
        m.put("events", events(invoiceUuid));
        return m;
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }
}