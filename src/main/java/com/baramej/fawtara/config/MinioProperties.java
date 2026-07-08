package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * MinIO configuration loaded from application.yml.
 * In production values come from Kubernetes secrets.
 */
@Data
@Component
@ConfigurationProperties(prefix = "fawtara.minio")
public class MinioProperties {
    private String endpoint;
    private String accessKey;
    private String secretKey;
    private String bucketXml;
    private String bucketQr;
}