package com.baramej.fawtara.controller;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.inbound.*;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.storage.MinioService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/** Received (incoming) invoices for the authenticated client — strictly isolated by clientId. */
@RestController
@RequestMapping("/api/v1/received")
@RequiredArgsConstructor
public class ReceivedController {

    private static final List<String> VISIBLE = List.of("DELIVERING", "DELIVERED");
    private static final Set<String> MODES = Set.of("API", "WEBHOOK", "ODOO");

    private final ReceivedDocumentRepository repo;
    private final ClientRepository clientRepository;
    private final ReceivedSnapshotService snapshots;
    private final ReceivedPdfService pdfService;
    private final ReceivedBusinessService business;
    private final InboundDeliveryService delivery;
    private final ReceivedPushService push;
    private final MinioService minioService;
    private final MinioProperties minioProperties;

    // ── Reading ───────────────────────────────────────────────────

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String status,
                                    @RequestParam(required = false) String businessStatus,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size,
                                    HttpServletRequest req) {
        Client c = client(req);
        List<String> statuses = status == null ? VISIBLE : List.of(status.toUpperCase());
        Page<ReceivedDocument> p = repo.search(c.getClientId(), statuses,
                businessStatus == null ? null : businessStatus.toUpperCase(),
                (from == null ? LocalDate.of(2000, 1, 1) : from).atStartOfDay(),
                (to == null ? LocalDate.of(2100, 1, 1) : to.plusDays(1)).atStartOfDay(),
                PageRequest.of(page, Math.min(size, 200)));
        return Map.of("items", p.getContent().stream().map(snapshots::summary).toList(),
                "page", p.getNumber(), "size", p.getSize(), "total", p.getTotalElements());
    }

    /**
     * Changes feed — poll with the returned cursor; every document whose state changed since is returned.
     * Use this to recover any missed webhook. Items are idempotent by receivedUuid (compare syncVersion).
     */
    @GetMapping("/changes")
    public Map<String, Object> changes(@RequestParam(required = false) String cursor,
                                       @RequestParam(defaultValue = "100") int limit,
                                       HttpServletRequest req) {
        Client c = client(req);
        LocalDateTime after = LocalDateTime.of(2000, 1, 1, 0, 0);
        long afterId = 0;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("~");
                after = LocalDateTime.parse(parts[0]);
                afterId = Long.parseLong(parts[1]);
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
            }
        }
        int n = Math.max(1, Math.min(limit, 500));
        List<ReceivedDocument> rows = repo.changes(c.getClientId(), VISIBLE, after, afterId, PageRequest.of(0, n));
        String next = cursor;
        if (!rows.isEmpty()) {
            ReceivedDocument last = rows.get(rows.size() - 1);
            next = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    (last.getUpdatedAt() + "~" + last.getId()).getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows.stream().map(snapshots::summary).toList());
        out.put("nextCursor", next);
        out.put("hasMore", rows.size() == n);
        return out;
    }

    @GetMapping("/{uuid}")
    public Map<String, Object> detail(@PathVariable String uuid, HttpServletRequest req) {
        return snapshots.detail(own(req, uuid));
    }

    @GetMapping("/{uuid}/xml")
    public ResponseEntity<byte[]> xml(@PathVariable String uuid, HttpServletRequest req) throws Exception {
        ReceivedDocument d = own(req, uuid);
        if (d.getPayloadKey() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not available yet");
        byte[] bytes = minioService.download(d.getPayloadKey(), minioProperties.getBucketXml());
        return file(bytes, MediaType.APPLICATION_XML, fileName(d) + ".xml");
    }

    @GetMapping("/{uuid}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable String uuid, HttpServletRequest req) throws Exception {
        ReceivedDocument d = own(req, uuid);
        return file(pdfService.pdf(d), MediaType.APPLICATION_PDF, fileName(d) + ".pdf");
    }

    // ── Delivery confirmation ─────────────────────────────────────

    /** The client's system confirms it imported the document → MLS AP (if the MLS is still pending). */
    @PostMapping("/{uuid}/ack")
    public Map<String, Object> ack(@PathVariable String uuid,
                                   @RequestBody(required = false) Map<String, String> body,
                                   HttpServletRequest req) {
        own(req, uuid);
        ReceivedDocument d = delivery.confirm(uuid, body == null ? null : body.get("ref"));
        return snapshots.summary(d);
    }

    // ── Business decision ─────────────────────────────────────────

    @PostMapping("/{uuid}/accept")
    public Map<String, Object> accept(@PathVariable String uuid, @RequestBody(required = false) Map<String, String> b,
                                      HttpServletRequest req) {
        return decide(req, uuid, "ACCEPTED", b);
    }

    @PostMapping("/{uuid}/dispute")
    public Map<String, Object> dispute(@PathVariable String uuid, @RequestBody Map<String, String> b,
                                       HttpServletRequest req) {
        return decide(req, uuid, "DISPUTED", b);
    }

    @PostMapping("/{uuid}/reject")
    public Map<String, Object> reject(@PathVariable String uuid, @RequestBody Map<String, String> b,
                                      HttpServletRequest req) {
        return decide(req, uuid, "REJECTED", b);
    }

    private Map<String, Object> decide(HttpServletRequest req, String uuid, String decision, Map<String, String> b) {
        Client c = client(req);
        String actor = b != null && b.get("user") != null ? "client:" + b.get("user") : "client:" + c.getClientId();
        return snapshots.summary(business.decide(c.getClientId(), uuid, decision,
                b == null ? null : b.get("note"), b == null ? null : b.get("reasonCode"), actor));
    }

    // ── Delivery settings (self-service) ──────────────────────────

    @GetMapping("/settings")
    public Map<String, Object> settings(HttpServletRequest req) {
        Client c = client(req);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", ReceivedPushService.mode(c));
        m.put("webhookUrl", c.getInboundWebhookUrl());
        m.put("secretConfigured", c.getInboundWebhookSecret() != null);
        return m;
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody Map<String, String> body, HttpServletRequest req) {
        Client c = clientRepository.findByClientId(client(req).getClientId()).orElseThrow();
        Map<String, Object> out = applySettings(c, body);
        clientRepository.save(c);
        return out;
    }

    @PostMapping("/settings/rotate-secret")
    public Map<String, Object> rotateSecret(HttpServletRequest req) {
        Client c = clientRepository.findByClientId(client(req).getClientId()).orElseThrow();
        String secret = ReceivedPushService.newSecret();
        c.setInboundWebhookSecret(secret);
        clientRepository.save(c);
        return Map.of("secret", secret, "note", "Shown once — store it to verify X-Fawtara-Signature");
    }

    @PostMapping("/settings/test")
    public ReceivedPushService.Ack test(HttpServletRequest req) {
        return push.test(clientRepository.findByClientId(client(req).getClientId()).orElseThrow());
    }

    /** Shared with the admin controller. */
    public static Map<String, Object> applySettings(Client c, Map<String, String> body) {
        String mode = body.getOrDefault("mode", ReceivedPushService.mode(c)).toUpperCase();
        if (!MODES.contains(mode)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be API, WEBHOOK or ODOO");
        if (body.containsKey("webhookUrl")) {
            String url = body.get("webhookUrl");
            if (url != null && !url.isBlank() && !url.matches("(?i)^https?://.+")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "webhookUrl must be http(s)");
            }
            c.setInboundWebhookUrl(url == null || url.isBlank() ? null : url.trim());
        }
        if ("WEBHOOK".equals(mode) && c.getInboundWebhookUrl() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "webhookUrl is required for WEBHOOK mode");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if ("WEBHOOK".equals(mode) && c.getInboundWebhookSecret() == null) {
            String secret = ReceivedPushService.newSecret();
            c.setInboundWebhookSecret(secret);
            out.put("secret", secret);   // first time only
        }
        c.setInboundDeliveryMode(mode);
        out.put("mode", mode);
        out.put("webhookUrl", c.getInboundWebhookUrl());
        return out;
    }

    // ── helpers ───────────────────────────────────────────────────

    private Client client(HttpServletRequest req) {
        Client c = (Client) req.getAttribute("authenticatedClient");
        if (c == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return c;
    }

    private ReceivedDocument own(HttpServletRequest req, String uuid) {
        String clientId = client(req).getClientId();
        return repo.findByReceivedUuid(uuid)
                .filter(d -> clientId.equals(d.getClientId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
    }

    private static String fileName(ReceivedDocument d) {
        String n = d.getInvoiceNumber() != null ? d.getInvoiceNumber() : d.getReceivedUuid();
        return n.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static ResponseEntity<byte[]> file(byte[] bytes, MediaType type, String name) {
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(bytes);
    }
}