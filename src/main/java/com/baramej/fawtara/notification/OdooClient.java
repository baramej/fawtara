package com.baramej.fawtara.notification;

import com.baramej.fawtara.config.OdooProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Odoo JSON-RPC client.
 *
 * Authenticates with Odoo and calls model methods via
 * the standard Odoo JSON-RPC API.
 *
 * Endpoint: POST /web/dataset/call_kw
 *
 * Authentication flow:
 *   1. POST /web/session/authenticate → get session_id cookie
 *   2. POST /web/dataset/call_kw with cookie → call model method
 */
@Component
@Slf4j
public class OdooClient {

    private final OdooProperties properties;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    // Session cookie cached after first auth
    private String sessionCookie;

    public OdooClient(OdooProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Authenticate with Odoo and cache the session cookie.
     * Re-authenticates if session expired.
     */
    private String authenticate() throws Exception {
        Map<String, Object> params = Map.of(
                "db", properties.getDatabase(),
                "login", properties.getUsername(),
                "password", properties.getPassword()
        );

        Map<String, Object> body = Map.of(
                "jsonrpc", "2.0",
                "method", "call",
                "params", params
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.getUrl()
                        + "/web/session/authenticate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body)))
                .timeout(Duration.ofSeconds(10))
                .build();

        HttpResponse<String> response = httpClient.send(
                request, HttpResponse.BodyHandlers.ofString());

        // Extract session_id cookie
        String cookie = response.headers()
                .firstValue("set-cookie")
                .orElseThrow(() -> new RuntimeException(
                        "Odoo authentication failed — no session cookie"));

        // Extract just the session_id value
        String sessionId = cookie.split(";")[0];
        log.info("Odoo authenticated — session established");
        return sessionId;
    }

    /**
     * Call an Odoo model method via JSON-RPC.
     *
     * Equivalent to: self.env['model'].method(*args, **kwargs)
     */
    public Object callMethod(
            String model,
            String method,
            List<Object> args,
            Map<String, Object> kwargs) throws Exception {

        // Authenticate if needed
        if (sessionCookie == null) {
            sessionCookie = authenticate();
        }

        Map<String, Object> params = Map.of(
                "model", model,
                "method", method,
                "args", args,
                "kwargs", kwargs != null ? kwargs : Map.of()
        );

        Map<String, Object> body = Map.of(
                "jsonrpc", "2.0",
                "method", "call",
                "id", 1,
                "params", params
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.getUrl()
                        + "/web/dataset/call_kw"))
                .header("Content-Type", "application/json")
                .header("Cookie", sessionCookie)
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body)))
                .timeout(Duration.ofSeconds(30))
                .build();

        HttpResponse<String> response = httpClient.send(
                request, HttpResponse.BodyHandlers.ofString());

        Map<?, ?> responseMap = objectMapper.readValue(
                response.body(), Map.class);

        // Check for Odoo error
        if (responseMap.containsKey("error")) {
            // Session may have expired — re-authenticate once
            log.warn("Odoo call failed — re-authenticating");
            sessionCookie = authenticate();
            return callMethod(model, method, args, kwargs);
        }

        return responseMap.get("result");
    }
}