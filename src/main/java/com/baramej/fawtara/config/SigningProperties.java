package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Signing configuration loaded from application.yml.
 * In production these values come from Kubernetes secrets
 * injected as environment variables.
 */
@Data
@Component
@ConfigurationProperties(prefix = "fawtara.signing")
public class SigningProperties {
    private String keystorePath;
    private String keystorePassword;
    private String keyAlias;
    private String keyPassword;
    private String keystoreType;
}