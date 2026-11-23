package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "fawtara.qr")
public class QrProperties {
    /** Decimals for QR amounts + Seller UUID input (SA App. D example uses 3: "302.340") */
    private int amountDecimals = 3;
    /** true → client-supplied Seller UUID that does not match the formula = VALIDATION_FAILED */
    private boolean enforceSellerUuid = false;
}