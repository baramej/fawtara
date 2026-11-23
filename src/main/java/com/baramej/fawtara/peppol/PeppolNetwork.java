package com.baramej.fawtara.peppol;

import com.baramej.fawtara.config.PeppolProperties;
import com.helger.peppol.security.PeppolTrustedCA;
import com.helger.peppol.sml.ESML;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.smpclient.peppol.SMPClientReadOnly;
import com.helger.smpclient.url.PeppolNaptrURLProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.KeyStore;
import java.security.cert.X509Certificate;

/** SML / SMP / trust anchors for the configured environment. */
@Component
@RequiredArgsConstructor
public class PeppolNetwork {

    private final PeppolProperties props;

    private volatile KeyStore smpTrustStore;

    public ESML sml() {
        return props.isProductionNetwork() ? ESML.DIGIT_PRODUCTION : ESML.DIGIT_TEST;
    }

    public SMPClientReadOnly smpClient(IParticipantIdentifier participant) throws Exception {
        SMPClientReadOnly client = new SMPClientReadOnly(PeppolNaptrURLProvider.INSTANCE, participant, sml());
        client.setTrustStore(smpTrustStore());
        return client;
    }

    public KeyStore smpTrustStore() throws Exception {
        if (smpTrustStore == null) {
            synchronized (this) {
                if (smpTrustStore == null) {
                    KeyStore ks = KeyStore.getInstance("PKCS12");
                    ks.load(null, null);
                    int i = 0;
                    var certs = props.isProductionNetwork()
                            ? PeppolTrustedCA.peppolProductionSMP()
                            .getAllTrustedAPCertificates()
                            .getAllTrustedCACertificates()
                            : PeppolTrustedCA.peppolTestSMP()
                            .getAllTrustedAPCertificates()
                            .getAllTrustedCACertificates();
                    for (X509Certificate c : certs) ks.setCertificateEntry("smp-ca-" + (i++), c);
                    smpTrustStore = ks;
                }
            }
        }
        return smpTrustStore;
    }
}