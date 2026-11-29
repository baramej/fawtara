package com.baramej.fawtara.inbound;

import com.baramej.fawtara.config.InboundDeliveryProperties;
import com.baramej.fawtara.config.OdooWebhookProperties;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pushes received documents to the client (own webhook or the portal Odoo).
 *
 * Signature: X-Fawtara-Signature: t={unix},v1={hex HMAC-SHA256(secret, t + "." + body)}
 * Confirmation contract: HTTP 2xx + JSON {"received": true, "ref": "<their id>"}
 * (Odoo json-rpc style {"result": {...}} is also understood).
 * Clients must de-duplicate by document.receivedUuid (a push can be repeated).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReceivedPushService {

    public record Ack(boolean delivered, boolean confirmed, String ref, String error) {}

    private final InboundDeliveryProperties props;
    private final OdooWebhookProperties odooProps;
    private final ClientRepository clientRepository;
    private final ReceivedDocumentRepository receivedRepository;
    private final ReceivedSnapshotService snapshots;
    private final ObjectMapper objectMapper;

    private final ExecutorService eventExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "received-events");
        t.setDaemon(true);
        return t;
    });
    private volatile HttpClient http;

    public static String newSecret() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String mode(Client c) {
        return c == null || c.getInboundDeliveryMode() == null ? "API" : c.getInboundDeliveryMode();
    }

    /** Synchronous delivery push (used by InboundDeliveryService). */
    public Ack deliver(ReceivedDocument d, Client c) {
        try {
            String body = objectMapper.writeValueAsString(
                    snapshots.pushPayload(d, "received.delivered", props.isIncludeXml()));
            return post(c, "received.delivered", body);
        } catch (Exception e) {
            return new Ack(false, false, null, e.getMessage());
        }
    }

    /** Connectivity test from the settings endpoint. */
    public Ack test(Client c) {
        try {
            String body = objectMapper.writeValueAsString(Map.of("event", "ping", "payloadVersion", 1,
                    "deliveryId", UUID.randomUUID().toString(), "clientId", c.getClientId()));
            return post(c, "ping", body);
        } catch (Exception e) {
            return new Ack(false, false, null, e.getMessage());
        }
    }

    /**
     * Best-effort state-change event (tax status, business decision, MLS) — after commit, async, no retry.
     * Missed events are recovered by the client through GET /api/v1/received/changes.
     */
    public void notifyUpdated(String receivedUuid, String event) {
        Runnable task = () -> eventExecutor.execute(() -> {
            try {
                ReceivedDocument d = receivedRepository.findByReceivedUuid(receivedUuid).orElse(null);
                if (d == null || d.getClientId() == null || !"DELIVERED".equals(d.getStatus())) return;
                Client c = clientRepository.findByClientId(d.getClientId()).orElse(null);
                if ("API".equals(mode(c))) return;
                Ack ack = post(c, event, objectMapper.writeValueAsString(snapshots.pushPayload(d, event, false)));
                if (!ack.delivered()) log.warn("Received event {} for {} not delivered: {}", event, receivedUuid, ack.error());
            } catch (Exception e) {
                log.warn("Received event {} for {} failed: {}", event, receivedUuid, e.getMessage());
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { task.run(); }
            });
        } else {
            task.run();
        }
    }

    // ── HTTP ──────────────────────────────────────────────────────

    private Ack post(Client c, String event, String body) {
        String mode = mode(c);
        String url, secret;
        if ("ODOO".equals(mode)) {
            if (odooProps.getUrl() == null) return new Ack(false, false, null, "fawtara.odoo.webhook.url not set");
            url = odooProps.getUrl().replaceAll("/+$", "") + props.getOdooPath();
            secret = odooProps.getApiKey();
        } else if ("WEBHOOK".equals(mode)) {
            url = c.getInboundWebhookUrl();
            secret = c.getInboundWebhookSecret();
        } else {
            return new Ack(false, false, null, "Client uses API (pull) delivery");
        }
        if (url == null || url.isBlank() || secret == null) {
            return new Ack(false, false, null, "Webhook URL or secret not configured");
        }

        try {
            long t = Instant.now().getEpochSecond();
            HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("X-Fawtara-Event", event)
                    .header("X-Fawtara-Client", c.getClientId())
                    .header("X-Fawtara-Signature", "t=" + t + ",v1=" + hmac(secret, t + "." + body))
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if ("ODOO".equals(mode) && odooProps.getDatabase() != null) {
                rb.header("X-Odoo-Database", odooProps.getDatabase());
            }
            HttpResponse<String> resp = client().send(rb.build(), HttpResponse.BodyHandlers.ofString());
            int sc = resp.statusCode();
            if (sc < 200 || sc >= 300) {
                return new Ack(false, false, null, "HTTP " + sc + " " + abbreviate(resp.body()));
            }
            boolean confirmed = false;
            String ref = null;
            try {
                JsonNode root = objectMapper.readTree(resp.body());
                JsonNode n = root.has("result") ? root.get("result") : root;
                confirmed = n.path("received").asBoolean(false);
                ref = n.hasNonNull("ref") ? n.get("ref").asText() : null;
            } catch (Exception ignore) { /* non-JSON 2xx = delivered, not confirmed */ }
            return new Ack(true, confirmed, ref, null);
        } catch (Exception e) {
            return new Ack(false, false, null, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private HttpClient client() {
        if (http == null) {
            synchronized (this) {
                if (http == null) http = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(props.getTimeoutSeconds())).build();
            }
        }
        return http;
    }

    static String hmac(String secret, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    private static String abbreviate(String s) {
        return s == null ? "" : (s.length() > 300 ? s.substring(0, 300) + "…" : s);
    }
}