package com.baramej.fawtara.storage;

import com.baramej.fawtara.config.MinioProperties;
import io.minio.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * MinIO storage service.
 *
 * Handles upload of signed invoice XML and QR code PNG
 * to MinIO S3-compatible object storage.
 *
 * Object key structure:
 *   XML: invoices/{companyVatin}/{year}/{month}/{uuid}.xml
 *   QR:  qr/{companyVatin}/{year}/{month}/{uuid}.png
 *
 * This structure allows:
 *   - Per-tenant isolation (by VATIN prefix)
 *   - Time-based retrieval (year/month)
 *   - Direct S3 URL for download
 */
@Service
@Slf4j
public class MinioService {

    private final MinioClient minioClient;
    private final MinioProperties properties;

    public MinioService(MinioProperties properties) {
        this.properties = properties;
        this.minioClient = MinioClient.builder()
                .endpoint(properties.getEndpoint())
                .credentials(
                        properties.getAccessKey(),
                        properties.getSecretKey())
                .build();

        // Ensure buckets exist at startup
        ensureBucketExists(properties.getBucketXml());
        ensureBucketExists(properties.getBucketQr());

        log.info("MinIO client initialised — endpoint: {}, " +
                        "xml bucket: {}, qr bucket: {}",
                properties.getEndpoint(),
                properties.getBucketXml(),
                properties.getBucketQr());
    }

    /**
     * Upload signed XML to MinIO.
     * Returns the object key (stored in PostgreSQL).
     */
    public String uploadTdd(
            String companyVatin,
            String invoiceUuid,
            String tddXml) throws Exception {

        java.time.LocalDate now = java.time.LocalDate.now();
        String objectKey = String.format("tdd/%s/%d/%02d/%s.xml",
                companyVatin,
                now.getYear(),
                now.getMonthValue(),
                invoiceUuid);



        byte[] content = tddXml.getBytes(
                java.nio.charset.StandardCharsets.UTF_8);

        minioClient.putObject(PutObjectArgs.builder()
                .bucket(properties.getBucketXml())
                .object(objectKey)
                .stream(new ByteArrayInputStream(content),
                        content.length, -1)
                .contentType("application/xml")
                .build());

        log.info("TDD uploaded to MinIO — key: {}, size: {} bytes",
                objectKey, content.length);

        return objectKey;
    }
    /** mls/{vatin}/{yyyy}/{MM}/{id}.xml — raw MLS kept for audit (SA App. C.1) */
    public String uploadMls(String companyVatin, String id, String xml) throws Exception {
        java.time.LocalDate now = java.time.LocalDate.now();
        String objectKey = String.format("mls/%s/%d/%02d/%s.xml",
                companyVatin == null ? "unknown" : companyVatin,
                now.getYear(), now.getMonthValue(), id);
        byte[] content = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        minioClient.putObject(PutObjectArgs.builder()
                .bucket(properties.getBucketXml())
                .object(objectKey)
                .stream(new ByteArrayInputStream(content), content.length, -1)
                .contentType("application/xml")
                .build());
        return objectKey;
    }
    /** {prefix}/{vatin}/{yyyy}/{MM}/{name} in the XML bucket — used for received documents. */
    public String uploadObject(String prefix, String companyVatin, String name,
                               byte[] content, String contentType) throws Exception {
        java.time.LocalDate now = java.time.LocalDate.now();
        String objectKey = String.format("%s/%s/%d/%02d/%s", prefix,
                companyVatin == null ? "unknown" : companyVatin,
                now.getYear(), now.getMonthValue(), name);
        minioClient.putObject(PutObjectArgs.builder()
                .bucket(properties.getBucketXml())
                .object(objectKey)
                .stream(new ByteArrayInputStream(content), content.length, -1)
                .contentType(contentType)
                .build());
        return objectKey;
    }
    public String uploadSignedXml(
            String companyVatin,
            String invoiceUuid,
            String signedXml) throws Exception {

        String objectKey = buildXmlKey(companyVatin, invoiceUuid);
        byte[] content = signedXml.getBytes(StandardCharsets.UTF_8);

        minioClient.putObject(PutObjectArgs.builder()
                .bucket(properties.getBucketXml())
                .object(objectKey)
                .stream(new ByteArrayInputStream(content),
                        content.length, -1)
                .contentType("application/xml")
                .build());

        log.info("XML uploaded to MinIO — key: {}, size: {} bytes",
                objectKey, content.length);

        return objectKey;
    }

    /**
     * Upload QR code PNG to MinIO.
     * QR is stored as base64 in context — decode to bytes first.
     * Returns the object key (stored in PostgreSQL).
     */
    public String uploadQrCode(
            String companyVatin,
            String invoiceUuid,
            String qrBase64) throws Exception {

        String objectKey = buildQrKey(companyVatin, invoiceUuid);
        byte[] content = Base64.getDecoder().decode(qrBase64);

        minioClient.putObject(PutObjectArgs.builder()
                .bucket(properties.getBucketQr())
                .object(objectKey)
                .stream(new ByteArrayInputStream(content),
                        content.length, -1)
                .contentType("image/png")
                .build());

        log.info("QR uploaded to MinIO — key: {}, size: {} bytes",
                objectKey, content.length);

        return objectKey;
    }

    /**
     * Generate a presigned URL for temporary download access.
     * Valid for 1 hour. Used for client download links.
     */
    public String getPresignedXmlUrl(String objectKey) {
        try {
            return minioClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .bucket(properties.getBucketXml())
                            .object(objectKey)
                            .expiry(3600) // 1 hour
                            .method(io.minio.http.Method.GET)
                            .build());
        } catch (Exception e) {
            log.error("Failed to generate presigned URL for: {}",
                    objectKey, e);
            return null;
        }
    }

    // ── Object key builders ───────────────────────────────────

    /**
     * invoices/OM1112345678/2026/07/uuid.xml
     */
    private String buildXmlKey(
            String companyVatin, String invoiceUuid) {
        java.time.LocalDate now = java.time.LocalDate.now();
        return String.format("invoices/%s/%d/%02d/%s.xml",
                companyVatin,
                now.getYear(),
                now.getMonthValue(),
                invoiceUuid);
    }

    /**
     * qr/OM1112345678/2026/07/uuid.png
     */
    private String buildQrKey(
            String companyVatin, String invoiceUuid) {
        java.time.LocalDate now = java.time.LocalDate.now();
        return String.format("qr/%s/%d/%02d/%s.png",
                companyVatin,
                now.getYear(),
                now.getMonthValue(),
                invoiceUuid);
    }

    // ── Bucket management ─────────────────────────────────────

    private void ensureBucketExists(String bucketName) {
        try {
            boolean exists = minioClient.bucketExists(
                    BucketExistsArgs.builder()
                            .bucket(bucketName)
                            .build());
            if (!exists) {
                minioClient.makeBucket(
                        MakeBucketArgs.builder()
                                .bucket(bucketName)
                                .build());
                log.info("MinIO bucket created: {}", bucketName);
            } else {
                log.info("MinIO bucket exists: {}", bucketName);
            }
        } catch (Exception e) {
            log.error("Failed to ensure bucket exists: {}",
                    bucketName, e);
        }
    }
    public byte[] download(String objectKey, String bucket) throws Exception {
        try (InputStream stream = minioClient.getObject(
                GetObjectArgs.builder()
                        .bucket(bucket)
                        .object(objectKey)
                        .build())) {
            return stream.readAllBytes();
        }
    }
}