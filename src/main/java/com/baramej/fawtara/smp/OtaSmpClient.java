package com.baramej.fawtara.smp;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.domain.SmpDocumentType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;

/**
 * OTA central SMP wrapper API (Oman SMP API Specification v1.0), mTLS with our AP certificate.
 *   PUT    /{participantId}/services/{documentTypeId}  — create participant + capability, push to SML/Directory
 *   DELETE /{participantId}/services/{documentTypeId}  — remove one capability
 *   DELETE /{participantId}                            — remove participant from SMP, SML, Directory
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OtaSmpClient {

    private static final String PARTICIPANT_SCHEME = "iso6523-actorid-upis";

    private final PeppolProperties props;

    @Value("${fawtara.signing.keystore-path}")
    private String keystorePath;

    @Value("${fawtara.signing.keystore-password}")
    private String keystorePassword;

    private volatile HttpClient http;
    private volatile String certificateBase64;

    public record SmpResponse(int status, String body) {
        public boolean ok() { return status >= 200 && status < 300; }
        public boolean notFound() { return status == 404; }
    }

    public record BusinessCard(String nameEn, String nameAr, String countryCode, LocalDate registrationDate) {}

    public SmpResponse putServiceMetadata(String participantId, SmpDocumentType doc, BusinessCard card) {
        String url = serviceUrl(participantId, doc);
        String body = buildBody(participantId, doc, card);
        log.info("SMP PUT — {} / {}", participantId, doc);
        return send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/xml;charset=UTF-8")
                .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    public SmpResponse deleteServiceMetadata(String participantId, SmpDocumentType doc) {
        log.info("SMP DELETE capability — {} / {}", participantId, doc);
        return send(HttpRequest.newBuilder(URI.create(serviceUrl(participantId, doc))).DELETE());
    }

    public SmpResponse deleteParticipant(String participantId) {
        String url = base() + "/" + enc(PARTICIPANT_SCHEME + "::" + participantId);
        log.info("SMP DELETE participant — {}", participantId);
        return send(HttpRequest.newBuilder(URI.create(url)).DELETE());
    }

    // ── internals ─────────────────────────────────────────────────

    private SmpResponse send(HttpRequest.Builder builder) {
        try {
            HttpResponse<String> r = client().send(builder.timeout(Duration.ofSeconds(60)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 300) {
                log.warn("SMP responded HTTP {} — {}", r.statusCode(), abbreviate(r.body()));
            }
            return new SmpResponse(r.statusCode(), r.body());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new SmpUnavailableException("OTA SMP not reachable: " + e.getMessage(), e);
        }
    }

    private String serviceUrl(String participantId, SmpDocumentType doc) {
        return base() + "/" + enc(PARTICIPANT_SCHEME + "::" + participantId) + "/services/" + enc(doc.fullId());
    }

    private String base() {
        String b = props.getSmpRegistrationUrl();
        if (b == null || b.isBlank()) throw new IllegalStateException("fawtara.peppol.smp-registration-url not configured");
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String buildBody(String participantId, SmpDocumentType doc, BusinessCard card) {
        StringBuilder bc = new StringBuilder();
        if (card != null) {
            bc.append("  <BusinessCard xmlns=\"http://www.peppol.eu/schema/pd/businesscard/20180621/\">\n")
                    .append("    <BusinessEntity registrationDate=\"")
                    .append(card.registrationDate() != null ? card.registrationDate() : LocalDate.now()).append("\">\n")
                    .append("      <Name language=\"en\">").append(esc(card.nameEn())).append("</Name>\n");
            if (card.nameAr() != null && !card.nameAr().isBlank()) {
                bc.append("      <Name language=\"ar\">").append(esc(card.nameAr())).append("</Name>\n");
            }
            bc.append("      <CountryCode>").append(card.countryCode() != null ? card.countryCode() : "OM")
                    .append("</CountryCode>\n")
                    .append("    </BusinessEntity>\n")
                    .append("  </BusinessCard>\n");
        }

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
                %s</ParticipantDetails>
                """.formatted(
                PARTICIPANT_SCHEME, esc(participantId),
                doc.scheme, esc(doc.value),
                SmpDocumentType.PROCESS_SCHEME, doc.processId,
                esc(props.getApEndpointUrl()),
                certificate(),
                esc("Fawtara " + doc.description),
                bc);
    }

    private HttpClient client() throws Exception {
        if (http == null) {
            synchronized (this) {
                if (http == null) {
                    KeyStore ks = loadKeystore();
                    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                    kmf.init(ks, keystorePassword.toCharArray());
                    SSLContext ssl = SSLContext.getInstance("TLS");
                    ssl.init(kmf.getKeyManagers(), null, null);
                    http = HttpClient.newBuilder().sslContext(ssl).connectTimeout(Duration.ofSeconds(20)).build();
                }
            }
        }
        return http;
    }

    private String certificate() {
        if (certificateBase64 == null) {
            try {
                KeyStore ks = loadKeystore();
                String alias = ks.aliases().nextElement();
                X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
                certificateBase64 = Base64.getEncoder().encodeToString(cert.getEncoded());
            } catch (Exception e) {
                throw new IllegalStateException("Cannot read AP certificate from keystore", e);
            }
        }
        return certificateBase64;
    }

    private KeyStore loadKeystore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keystorePath.replace("file:", ""))) {
            ks.load(in, keystorePassword.toCharArray());
        }
        return ks;
    }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static String abbreviate(String s) {
        return s == null ? "" : (s.length() > 500 ? s.substring(0, 500) + "…" : s);
    }
}