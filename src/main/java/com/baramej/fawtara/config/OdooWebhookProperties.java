package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "fawtara.odoo.webhook")
public class OdooWebhookProperties {
    private boolean enabled = false;
    private String url;          // e.g. http://localhost:8069
    private String apiKey;       // secret shared between Spring Boot and Odoo
    private int timeoutSeconds = 10;
    private String database;     // Odoo DB name — sent as X-Odoo-Database header
}