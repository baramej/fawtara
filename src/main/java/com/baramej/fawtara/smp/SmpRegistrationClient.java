package com.baramej.fawtara.smp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.net.ssl.*;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Base64;

/**
 * OTA T-SMP Registration Client.
 *
 * Base URL: https://test-smp-ext-api.taxoman.gov.om/v1/secure/smp/wrapper
 * Method:   PUT /{participantId}/services/{documentTypeId}
 * Auth:     mTLS with G3 test certificate
 * Body:     application/xml — ParticipantDetails
 *
 * One PUT call per document type registers:
 *   - The participant in the SMP (created if not exists)
 *   - The document type + process + endpoint
 *   - Pushes to Peppol SML and Directory
 */
@Service
@Slf4j
public class SmpRegistrationClient {

    private static final String T_SMP_BASE =
            "https://test-smp-ext-api.taxoman.gov.om/v1/secure/smp/wrapper";

    // Our AP participant
    private static final String AP_SCHEME  = "iso6523-actorid-upis";
    private static final String AP_PID = "0248:POM001182";

    // Document type identifiers
    private static final String DOCTYPE_INVOICE =
            "peppol-doctype-wildcard::urn:oasis:names:specification:ubl:" +
                    "schema:xsd:Invoice-2::Invoice##urn:peppol:pint:billing-1@om-1::2.1";

    private static final String DOCTYPE_CREDIT_NOTE =
            "peppol-doctype-wildcard::urn:oasis:names:specification:ubl:" +
                    "schema:xsd:CreditNote-2::CreditNote##urn:peppol:pint:billing-1@om-1::2.1";

    private static final String DOCTYPE_MLS =
            "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:" +
                    "xsd:ApplicationResponse-2::ApplicationResponse##" +
                    "urn:peppol:edec:mls:1.0::2.1";

    // Process identifiers
    private static final String PROCESS_BILLING = "urn:peppol:bis:billing";
    private static final String PROCESS_MLS     = "urn:peppol:edec:mls";
    private static final String PROCESS_SCHEME  = "cenbii-procid-ubl";

    private static final String DOCTYPE_SELF_BILLING_INVOICE =
            "peppol-doctype-wildcard::urn:oasis:names:specification:ubl:" +
                    "schema:xsd:Invoice-2::Invoice##urn:peppol:pint:selfbilling-1@om-1::2.1";

    private static final String DOCTYPE_SELF_BILLING_CREDIT_NOTE =
            "peppol-doctype-wildcard::urn:oasis:names:specification:ubl:" +
                    "schema:xsd:CreditNote-2::CreditNote##urn:peppol:pint:selfbilling-1@om-1::2.1";

    private static final String PROCESS_SELF_BILLING = "urn:peppol:bis:selfbilling";

    @Value("${fawtara.peppol.ap-endpoint-url}")
    private String apEndpointUrl;

    @Value("${fawtara.signing.keystore-path}")
    private String keystorePath;

    @Value("${fawtara.signing.keystore-password}")
    private String keystorePassword;

    /**
     * Register all capabilities for our AP in the OTA T-SMP.
     * Call once — registers Invoice, Credit Note, and MLS.
     */
    public void registerAp() throws Exception {
        log.info("Registering AP in OTA T-SMP — PID: {}::{}",
                AP_SCHEME, AP_PID);

        // Load our G3 cert as base64 for the XML body
        String certBase64 = loadCertificateBase64();

        HttpClient client = buildMtlsClient();

        // Register Invoice reception capability
        registerDocumentType(client, DOCTYPE_INVOICE,
                PROCESS_BILLING, certBase64,
                "Fawtara PINT-OM Invoice (AP)");

        // Register Credit Note reception capability
        registerDocumentType(client, DOCTYPE_CREDIT_NOTE,
                PROCESS_BILLING, certBase64,
                "Fawtara PINT-OM Credit Note (AP)");

        // Register MLS reception capability — REQUIRED for submission tests
        registerDocumentType(client, DOCTYPE_MLS,
                PROCESS_MLS, certBase64,
                "Fawtara MLS ApplicationResponse");

        // Register Self-Billing Invoice reception capability
        registerDocumentType(client, DOCTYPE_SELF_BILLING_INVOICE,
                PROCESS_SELF_BILLING, certBase64,
                "Fawtara PINT-OM Self-Billing Invoice (AP)");

        // Register Self-Billing Credit Note reception capability
        registerDocumentType(client, DOCTYPE_SELF_BILLING_CREDIT_NOTE,
                PROCESS_SELF_BILLING, certBase64,
                "Fawtara PINT-OM Self-Billing Credit Note (AP)");

        log.info("AP registration complete — 5 document types registered");
    }

    /**
     * Register a single document type for our AP.
     */
    private void registerDocumentType(
            HttpClient client,
            String docTypeId,
            String processId,
            String certBase64,
            String serviceDescription) throws Exception {

        // URL-encode participantId and documentTypeId for path
        String encodedPid = URLEncoder.encode(
                AP_SCHEME + "::" + AP_PID,
                StandardCharsets.UTF_8);
        String encodedDocType = URLEncoder.encode(
                docTypeId, StandardCharsets.UTF_8);

        String url = T_SMP_BASE + "/" + encodedPid +
                "/services/" + encodedDocType;

        String body = buildXmlBody(
                AP_PID, docTypeId, processId,
                certBase64, serviceDescription);

        log.info("PUT {} — docType: {}", url,
                docTypeId.substring(0, Math.min(60, docTypeId.length())));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .PUT(HttpRequest.BodyPublishers.ofString(body,
                        StandardCharsets.UTF_8))
                .header("Content-Type", "application/xml;charset=UTF-8")
                .build();

        HttpResponse<String> response = client.send(
                request,
                HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() >= 200
                && response.statusCode() < 300) {
            log.info("SMP PUT OK — status: {}, docType fragment: ...{}",
                    response.statusCode(),
                    docTypeId.substring(
                            Math.max(0, docTypeId.length() - 40)));
        } else {
            log.error("SMP PUT FAILED — status: {}, body: {}",
                    response.statusCode(), response.body());
            throw new RuntimeException(
                    "SMP registration failed for " + docTypeId +
                            ": HTTP " + response.statusCode() +
                            " — " + response.body());
        }
    }

    /**
     * Build XML body per OTA SMP API spec ParticipantDetails format.
     */
    private String buildXmlBody(
            String participantValue,
            String docTypeId,
            String processId,
            String certBase64,
            String serviceDescription) {

        // Split docTypeId into scheme::value
        int sep = docTypeId.indexOf("::");
        String docScheme = docTypeId.substring(0, sep);
        String docValue  = docTypeId.substring(sep + 2);

        return """
        <ParticipantDetails>
          <smp:ServiceMetadata
            xmlns:wsa="http://www.w3.org/2005/08/addressing"
            xmlns:smp="http://busdox.org/serviceMetadata/publishing/1.0/"
            xmlns:id="http://busdox.org/transport/identifiers/1.0/">
            <smp:ServiceInformation>
              <id:ParticipantIdentifier scheme="%s">%s</id:ParticipantIdentifier>
              <id:DocumentIdentifier scheme="%s">%s</id:DocumentIdentifier>
              <smp:ProcessList>
                <smp:Process>
                  <id:ProcessIdentifier scheme="%s">%s</id:ProcessIdentifier>
                  <smp:ServiceEndpointList>
                    <smp:Endpoint transportProfile="peppol-transport-as4-v2_0">
                      <wsa:EndpointReference>
                        <wsa:Address>%s</wsa:Address>
                      </wsa:EndpointReference>
                      <smp:RequireBusinessLevelSignature>false</smp:RequireBusinessLevelSignature>
                      <smp:Certificate>%s</smp:Certificate>
                      <smp:ServiceDescription>%s</smp:ServiceDescription>
                      <smp:TechnicalContactUrl>https://tms.taxoman.gov.om/portal/</smp:TechnicalContactUrl>
                    </smp:Endpoint>
                  </smp:ServiceEndpointList>
                </smp:Process>
              </smp:ProcessList>
            </smp:ServiceInformation>
          </smp:ServiceMetadata>
          <BusinessCard xmlns="http://www.peppol.eu/schema/pd/businesscard/20180621/">
            <BusinessEntity registrationDate="2026-07-14">
              <Name language="en">Business and Digital Technology Center LLC</Name>
              <Name language="ar">بارامج للتكنولوجيا الرقمية والأعمال</Name>
              <CountryCode>OM</CountryCode>
            </BusinessEntity>
          </BusinessCard>
        </ParticipantDetails>
        """.formatted(
                AP_SCHEME, participantValue,
                docScheme, docValue,
                PROCESS_SCHEME, processId,
                apEndpointUrl,
                certBase64,
                serviceDescription);
    }

    /**
     * Load G3 certificate as Base64 DER for inclusion in SMP XML.
     */
    private String loadCertificateBase64() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        String path = keystorePath.replace("file:", "");
        try (InputStream is = new FileInputStream(path)) {
            ks.load(is, keystorePassword.toCharArray());
        }
        String alias = ks.aliases().nextElement();
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        return Base64.getEncoder().encodeToString(cert.getEncoded());
    }

    /**
     * Build mTLS HttpClient using G3 certificate for OTA T-SMP auth.
     */
    private HttpClient buildMtlsClient() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        String path = keystorePath.replace("file:", "");
        try (InputStream is = new FileInputStream(path)) {
            ks.load(is, keystorePassword.toCharArray());
        }

        KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, keystorePassword.toCharArray());

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(kmf.getKeyManagers(), null, null);

        return HttpClient.newBuilder()
                .sslContext(sslContext)
                .build();
    }

    // ── Legacy method — kept for SmpController compatibility ─────
    public void registerParticipant(String vatin) throws Exception {
        // For testbed: always register our AP, ignore vatin param
        registerAp();
    }

    public void deregisterParticipant(String vatin) throws Exception {
        // DELETE /{participantId} removes all document types
        HttpClient client = buildMtlsClient();
        String encodedPid = URLEncoder.encode(
                AP_SCHEME + "::" + AP_PID, StandardCharsets.UTF_8);
        String url = T_SMP_BASE + "/" + encodedPid;

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .DELETE()
                .build();

        HttpResponse<String> response = client.send(
                request, HttpResponse.BodyHandlers.ofString());
        log.info("SMP DELETE — status: {}", response.statusCode());
    }
}