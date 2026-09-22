package com.baramej.fawtara.webhook;

import com.baramej.fawtara.config.OdooWebhookProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class OdooWebhookService {

    private final OdooWebhookProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * Push invoice status update to Odoo asynchronously.
     * Called after every status change in the pipeline.
     * Non-blocking — failures are logged but do not affect processing.
     */
    @Async
    public void pushStatusUpdate(String invoiceUuid,
                                 String status,
                                 String errorDetail,
                                 String clearanceId) {
        if (!properties.isEnabled()) {
            log.debug("Odoo webhook disabled — skipping push for uuid: {}",
                    invoiceUuid);
            return;
        }

        try {
            Map<String, Object> payload = Map.of(
                    "invoiceUuid",  invoiceUuid,
                    "status",       status,
                    "errorDetail",  errorDetail != null ? errorDetail : "",
                    "clearanceId",  clearanceId != null ? clearanceId : "",
                    "apiKey",       properties.getApiKey()
            );

            String body = objectMapper.writeValueAsString(payload);

            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(
                            properties.getTimeoutSeconds()))
                    .build();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(
                            properties.getUrl()
                                    + "/fawtara/webhook/invoice-status"))
                    .header("Content-Type", "application/json")
                    .header("X-Fawtara-Webhook-Key", properties.getApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                    .build();

            HttpResponse<String> response = client.send(
                    request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                log.info("Odoo webhook sent — uuid: {}, status: {}",
                        invoiceUuid, status);
            } else {
                log.warn("Odoo webhook non-200 — uuid: {}, status: {}, "
                                + "httpStatus: {}, body: {}",
                        invoiceUuid, status,
                        response.statusCode(), response.body());
            }

        } catch (Exception e) {
            log.warn("Odoo webhook failed — uuid: {}, error: {}",
                    invoiceUuid, e.getMessage());
            // Never throw — webhook failure must not affect invoice processing
        }
    }
}