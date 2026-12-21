package com.baramej.fawtara.webhook;

import com.baramej.fawtara.config.OdooWebhookProperties;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.repository.InvoiceLineRepository;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Pushes invoice state to Odoo.
 *
 * Every push carries a FULL snapshot of the invoice (header, parties,
 * totals, lines, clientId, source, environment) so Odoo can CREATE the
 * record if it has never seen it — this is what makes invoices sent
 * directly through the API (not via the Odoo portal) visible in Odoo.
 *
 * The snapshot is built synchronously in the caller's thread (so it
 * reflects the in-memory state, even before the caller's transaction
 * commits) and sent asynchronously with a small retry. Failures are
 * logged and never affect invoice processing. Odoo can always recover
 * missed pushes with its "Sync from Fawtara" action (GET /api/v1/invoice).
 *
 * Top-level keys invoiceUuid / status / errorDetail / clearanceId are
 * kept for backwards compatibility with the old Odoo webhook controller.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OdooWebhookService {

    private static final long[] RETRY_DELAYS_SECONDS = {0, 5, 30};

    private final OdooWebhookProperties properties;
    private final ObjectMapper objectMapper;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineRepository invoiceLineRepository;
    private final com.baramej.fawtara.service.InvoiceTimelineService timelineService;
    private final com.baramej.fawtara.service.InvoiceStateMachine stateMachine;


    private volatile HttpClient httpClient;

    // ── Public API ────────────────────────────────────────────────

    /** Push the full current state of an invoice. */
    public void pushInvoice(Invoice invoice, List<InvoiceLine> lines) {
        if (!properties.isEnabled() || invoice == null) return;
        try {
            Map<String, Object> payload = buildPayload(invoice, lines);
            sendWithRetry(invoice.getInvoiceUuid(),
                    String.valueOf(payload.get("status")),
                    objectMapper.writeValueAsString(payload), 0);
        } catch (Exception e) {
            log.warn("Odoo webhook payload build failed — uuid: {}, error: {}",
                    invoice.getInvoiceUuid(), e.getMessage());
        }
    }

    /**
     * Legacy signature — loads the invoice and pushes a full snapshot,
     * overriding status / error / clearance with the values given
     * (the caller's transaction may not have committed them yet).
     */
    /**
     * Push the current committed state of an invoice to Odoo.
     * Status/error arguments are kept for backward compatibility and only
     * override the snapshot when given (clearanceId is ignored — no clearance in Oman).
     */
    public void pushStatusUpdate(String invoiceUuid,
                                 String status,
                                 String errorDetail,
                                 String ignoredClearanceId) {
        if (!properties.isEnabled()) return;
        try {
            invoiceRepository.findByInvoiceUuid(invoiceUuid).ifPresentOrElse(inv -> {
                if (status != null) inv.setStatus(status);
                if (errorDetail != null) inv.setErrorDetail(errorDetail);
                pushInvoice(inv, invoiceLineRepository.findByInvoiceUuidOrderByLineIdAsc(invoiceUuid));
            }, () -> log.warn("Odoo webhook — invoice not found: {}", invoiceUuid));
        } catch (Exception e) {
            log.warn("Odoo webhook failed — uuid: {}, error: {}", invoiceUuid, e.getMessage());
        }
    }

    // ── Payload ───────────────────────────────────────────────────

    private Map<String, Object> buildPayload(Invoice inv, List<InvoiceLine> lines) {
        Map<String, Object> invoice = new LinkedHashMap<>();
        invoice.put("invoiceUuid", inv.getInvoiceUuid());
        invoice.put("invoiceUuidV5", inv.getInvoiceUuidV5());
        invoice.put("tddUuid", inv.getTddUuid());
        invoice.put("invoiceNumber", inv.getInvoiceNumber());
        invoice.put("clientId", inv.getClientId());
        invoice.put("companyVatin", inv.getCompanyVatin());
        invoice.put("environment", inv.getEnvironment());
        invoice.put("source", inv.getSource());
        invoice.put("allowedActions", stateMachine.allowed(inv).stream().map(Enum::name).toList());
        invoice.put("holdReason", inv.getHoldReason());
        invoice.put("cancelReason", inv.getCancelReason());
        invoice.put("supersededBy", inv.getSupersededBy());
        invoice.put("previousInvoiceUuid", inv.getPreviousInvoiceUuid());
        invoice.put("invoiceTypeCode", inv.getInvoiceTypeCode());
        invoice.put("transactionType", inv.getTransactionType());
        invoice.put("issueDate", str(inv.getIssueDate()));
        invoice.put("issueTime", inv.getIssueTime());
        invoice.put("currencyCode", inv.getCurrencyCode());
        invoice.put("invoiceNote", inv.getInvoiceNote());
        invoice.put("contractReference", inv.getContractReference());
        invoice.put("purchaseOrderReference", inv.getPurchaseOrderRef());

        invoice.put("sellerName", inv.getSellerName());
        invoice.put("sellerVatin", inv.getSellerVatin());
        invoice.put("sellerAddressLine1", inv.getSellerAddressLine1());
        invoice.put("sellerAddressLine2", inv.getSellerAddressLine2());
        invoice.put("sellerAddressLine3", inv.getSellerAddressLine3());
        invoice.put("sellerCity", inv.getSellerCity());
        invoice.put("sellerPostCode", inv.getSellerPostCode());
        invoice.put("sellerCountryCode", inv.getSellerCountryCode());
        invoice.put("sellerContactName", inv.getSellerContactName());
        invoice.put("sellerContactPhone", inv.getSellerContactPhone());
        invoice.put("sellerContactEmail", inv.getSellerContactEmail());

        invoice.put("buyerName", inv.getBuyerName());
        invoice.put("buyerVatin", inv.getBuyerVatin());
        invoice.put("buyerAddressLine1", inv.getBuyerAddressLine1());
        invoice.put("buyerAddressLine2", inv.getBuyerAddressLine2());
        invoice.put("buyerAddressLine3", inv.getBuyerAddressLine3());
        invoice.put("buyerCity", inv.getBuyerCity());
        invoice.put("buyerPostCode", inv.getBuyerPostCode());
        invoice.put("buyerCountryCode", inv.getBuyerCountryCode());

        invoice.put("precedingInvoiceNumber", inv.getPrecedingInvoiceNumber());
        invoice.put("precedingInvoiceUuid", inv.getPrecedingInvoiceUuid());
        invoice.put("precedingInvoiceDate", str(inv.getPrecedingInvoiceDate()));
        invoice.put("creditNoteReasonCode", inv.getPrecedingReasonCode());

        invoice.put("totalAmountWithoutTax", num(inv.getTotalAmountWithoutTax()));
        invoice.put("totalTaxAmount", num(inv.getTotalTaxAmount()));
        invoice.put("totalAmountWithTax", num(inv.getTotalAmountWithTax()));
        invoice.put("amountDueForPayment", num(inv.getAmountDueForPayment()));

        invoice.put("status", inv.getStatus());
        invoice.put("deliveryStatus", inv.getDeliveryStatus());
        invoice.put("taxStatus", inv.getTaxStatus());
        invoice.put("routingScenario", inv.getRoutingScenario());
        invoice.put("receiverParticipantId", inv.getReceiverParticipantId());
        invoice.put("previousInvoiceUuid", inv.getPreviousInvoiceUuid());
        invoice.put("transmittedAt", str(inv.getTransmittedAt()));
        invoice.put("completedAt", str(inv.getCompletedAt()));
        invoice.put("updatedAt", str(inv.getUpdatedAt()));
        invoice.put("syncVersion", inv.getUpdatedAt() == null ? 0L
                : inv.getUpdatedAt().toInstant(java.time.ZoneOffset.UTC).toEpochMilli());
        invoice.put("errorDetail", inv.getErrorDetail());
        invoice.put("findings", timelineService.findings(inv.getInvoiceUuid()));
        invoice.put("transmissions", timelineService.transmissions(inv.getInvoiceUuid()));
        invoice.put("events", timelineService.events(inv.getInvoiceUuid()));
        invoice.put("createdAt", str(inv.getCreatedAt()));

        List<Map<String, Object>> lineList = new ArrayList<>();
        if (lines != null) {
            for (InvoiceLine l : lines) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("lineId", l.getLineId());
                m.put("itemName", l.getItemName());
                m.put("quantity", num(l.getQuantity()));
                m.put("unitCode", l.getUnitCode());
                m.put("unitPrice", num(l.getUnitPrice()));
                m.put("lineNetAmount", num(l.getLineNetAmount()));
                m.put("vatCategoryCode", l.getVatCategoryCode());
                m.put("vatRate", num(l.getVatRate()));
                m.put("vatAmount", num(l.getVatAmount()));
                m.put("serviceTypeCode", l.getServiceTypeCode());
                m.put("isicCode", l.getIsicCode());
                lineList.add(m);
            }
        }
        invoice.put("lines", lineList);

        Map<String, Object> payload = new LinkedHashMap<>();
        // legacy keys
        payload.put("invoiceUuid", inv.getInvoiceUuid());
        payload.put("status", inv.getStatus());
        payload.put("errorDetail", inv.getErrorDetail() != null ? inv.getErrorDetail() : "");
        payload.put("deliveryStatus", inv.getDeliveryStatus());
        payload.put("taxStatus", inv.getTaxStatus());
        payload.put("payloadVersion", 2);
        // full snapshot
        payload.put("invoice", invoice);
        return payload;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static Double num(BigDecimal b) {
        return b == null ? null : b.doubleValue();
    }

    // ── Transport ─────────────────────────────────────────────────

    private HttpClient client() {
        if (httpClient == null) {
            synchronized (this) {
                if (httpClient == null) {
                    httpClient = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(
                                    properties.getTimeoutSeconds()))
                            .build();
                }
            }
        }
        return httpClient;
    }

    private void sendWithRetry(String uuid, String status, String body, int attempt) {
        HttpRequest.Builder rb = HttpRequest.newBuilder()
                .uri(URI.create(properties.getUrl() + "/fawtara/webhook/invoice-status"))
                .header("Content-Type", "application/json")
                .header("X-Fawtara-Webhook-Key", properties.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()));
        if (properties.getDatabase() != null && !properties.getDatabase().isBlank()) {
            rb.header("X-Odoo-Database", properties.getDatabase());
        }
        HttpRequest request = rb.build();

        long delay = attempt == 0 ? RETRY_DELAYS_SECONDS[0] : 0;
        CompletableFuture
                .runAsync(() -> { }, CompletableFuture.delayedExecutor(delay, TimeUnit.SECONDS))
                .thenCompose(v -> client().sendAsync(request, HttpResponse.BodyHandlers.ofString()))
                .whenComplete((resp, err) -> {
                    boolean ok = err == null && resp.statusCode() == 200;
                    if (ok) {
                        log.info("Odoo webhook sent — uuid: {}, status: {}", uuid, status);
                        return;
                    }
                    String why = err != null ? err.getMessage()
                            : "HTTP " + resp.statusCode() + " " + resp.body();
                    // 4xx (bad key / bad payload) will not fix itself — don't retry
                    boolean retryable = err != null || resp.statusCode() >= 500;
                    if (retryable && attempt + 1 < RETRY_DELAYS_SECONDS.length) {
                        log.warn("Odoo webhook attempt {} failed — uuid: {}, {} — retrying with fresh snapshot",
                                attempt + 1, uuid, why);
                        retryFresh(uuid, attempt + 1);
                    } else {
                        log.warn("Odoo webhook gave up — uuid: {}, status: {}, {}",
                                uuid, status, why);
                    }
                });
    }

    /** Rebuild the payload from the CURRENT DB state, so a retry never pushes stale data. */
    private void retryFresh(String uuid, int attempt) {
        CompletableFuture.runAsync(() -> {
            try {
                invoiceRepository.findByInvoiceUuid(uuid).ifPresent(inv -> {
                    try {
                        Map<String, Object> payload = buildPayload(inv,
                                invoiceLineRepository.findByInvoiceUuidOrderByLineIdAsc(uuid));
                        sendWithRetry(uuid, String.valueOf(payload.get("status")),
                                objectMapper.writeValueAsString(payload), attempt);
                    } catch (Exception e) {
                        log.warn("Odoo webhook retry build failed — uuid: {}, {}", uuid, e.getMessage());
                    }
                });
            } catch (Exception e) {
                log.warn("Odoo webhook retry failed — uuid: {}, {}", uuid, e.getMessage());
            }
        }, CompletableFuture.delayedExecutor(RETRY_DELAYS_SECONDS[attempt], TimeUnit.SECONDS));
    }
}