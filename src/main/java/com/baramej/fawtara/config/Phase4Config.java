package com.baramej.fawtara.config;

import com.helger.peppol.security.PeppolTrustedCA;
import com.helger.phase4.crypto.AS4CryptoFactoryInMemoryKeyStore;
import com.helger.phase4.crypto.IAS4CryptoFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;

@Configuration
@Slf4j
public class Phase4Config {

    @Value("${fawtara.signing.keystore-path}")
    private String keystorePath;

    @Value("${fawtara.signing.keystore-password}")
    private String keystorePassword;

    @Value("${fawtara.peppol.mode:TESTBED}")
    private String peppolMode;

    @Bean
    public IAS4CryptoFactory as4CryptoFactory() {
        try {
            // ── Load signing keystore ──────────────────────────────
            KeyStore signingKS = KeyStore.getInstance("PKCS12");
            String path = keystorePath.replace("file:", "");
            try (InputStream is = new FileInputStream(path)) {
                signingKS.load(is, keystorePassword.toCharArray());
            }

            String alias = signingKS.aliases().nextElement();
            log.info("G3 keystore loaded — alias: {}, path: {}",
                    alias, path);

            X509Certificate cert =
                    (X509Certificate) signingKS.getCertificate(alias);
            if (cert != null) {
                log.info("G3 certificate — subject: {}, valid until: {}",
                        cert.getSubjectX500Principal().getName(),
                        cert.getNotAfter());
            }

            // ── Build truststore ───────────────────────────────────
            // Contains Peppol Test AP CA certs so phase4 can verify
            // the signature on AS4 receipts from the Testbed
            KeyStore trustKS = KeyStore.getInstance("PKCS12");
            trustKS.load(null, null);
            int i = 0;

            boolean production = "PRODUCTION".equalsIgnoreCase(peppolMode);
            var apCas = production
                    ? PeppolTrustedCA.peppolProductionAP().getAllTrustedAPCertificates().getAllTrustedCACertificates()
                    : PeppolTrustedCA.peppolTestAP().getAllTrustedAPCertificates().getAllTrustedCACertificates();
            log.info("Peppol AP trust anchors: {}", production ? "PRODUCTION" : "TEST");
            for (X509Certificate caCert : apCas) {
                trustKS.setCertificateEntry(
                        "peppol-ap-ca-" + (i++), caCert);
                log.info("Trust CA added: {}",
                        caCert.getSubjectX500Principal().getName());
            }

            // Add own cert chain too
            java.security.cert.Certificate[] chain =
                    signingKS.getCertificateChain(alias);
            if (chain != null) {
                for (java.security.cert.Certificate c : chain) {
                    if (c instanceof X509Certificate x509) {
                        trustKS.setCertificateEntry(
                                "own-chain-" + (i++), x509);
                    }
                }
            }

            log.info("Truststore built with {} cert(s) total", i);

            IAS4CryptoFactory factory =
                    new AS4CryptoFactoryInMemoryKeyStore(
                            signingKS,
                            alias,
                            keystorePassword.toCharArray(),
                            trustKS);

            log.info("Phase4 AS4 crypto factory ready — alias: {}",
                    alias);
            return factory;

        } catch (Exception e) {
            log.error("Failed to initialise AS4 crypto factory: {}",
                    e.getMessage(), e);
            throw new RuntimeException(
                    "AS4 crypto factory init failed", e);
        }
    }
}