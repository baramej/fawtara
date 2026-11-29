package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "fawtara.inbound")
public class InboundDeliveryProperties {
    /** WEBHOOK/ODOO: keep retrying the push this long; then MLS AB + document stays pullable */
    private int confirmWaitMinutes = 30;
    /** API (pull): wait this long for POST /received/{id}/ack before MLS AB (0 = AB immediately) */
    private int pullConfirmMinutes = 0;
    /** Back-off between push attempts (last value repeats) */
    private int[] retrySeconds = {30, 60, 120, 300, 600};
    /** Path on the portal Odoo (fawtara.odoo.webhook.url) for ODOO mode */
    private String odooPath = "/fawtara/webhook/received";
    private int timeoutSeconds = 10;
    /** Include the UBL XML (Base64) in the delivery push */
    private boolean includeXml = true;
    private long watchdogMs = 30_000;
}