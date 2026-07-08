package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.config.SigningProperties;
import com.baramej.fawtara.processor.ProcessingContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.xml.security.Init;
import org.apache.xml.security.signature.XMLSignature;
import org.apache.xml.security.transforms.Transforms;
import org.apache.xml.security.algorithms.MessageDigestAlgorithm;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

/**
 * Stage 6 — XMLDSig Enveloped Signature.
 *
 * Signs the UBL 2.1 invoice XML using RSA-SHA256 with
 * Apache Santuario (xmlsec).
 *
 * Signature type: Enveloped — the signature is embedded
 * inside the Invoice document itself.
 *
 * Algorithm choices:
 *   Canonicalization: C14N 1.0 (required by Peppol)
 *   Signature:        RSA-SHA256
 *   Digest:           SHA-256
 *
 * Certificate:
 *   Phase 1A: self-signed test certificate
 *   Phase 3:  Peppol G3 AP certificate from DigiCert
 */
@Component
@Slf4j
public class XmlSigningStage {

    private final SigningProperties signingProperties;
    private final ResourceLoader resourceLoader;

    // Loaded once at startup
    private PrivateKey privateKey;
    private X509Certificate certificate;

    static {
        // Initialise Apache Santuario XML security library
        // Must be called once before any signing operations
        Init.init();
    }

    public XmlSigningStage(SigningProperties signingProperties,
                           ResourceLoader resourceLoader) {
        this.signingProperties = signingProperties;
        this.resourceLoader = resourceLoader;
        loadKeystore();
    }

    /**
     * Load the private key and certificate from the keystore.
     * Called once at startup. Fails fast if keystore is missing
     * or misconfigured — better to catch at startup than at
     * runtime during invoice processing.
     */
    private void loadKeystore() {
        try {
            KeyStore keyStore = KeyStore.getInstance(
                    signingProperties.getKeystoreType());

            var keystoreResource = resourceLoader.getResource(
                    signingProperties.getKeystorePath());

            keyStore.load(
                    keystoreResource.getInputStream(),
                    signingProperties.getKeystorePassword().toCharArray());

            this.privateKey = (PrivateKey) keyStore.getKey(
                    signingProperties.getKeyAlias(),
                    signingProperties.getKeyPassword().toCharArray());

            this.certificate = (X509Certificate) keyStore.getCertificate(
                    signingProperties.getKeyAlias());

            log.info("Signing keystore loaded — alias: {}, " +
                            "subject: {}, valid until: {}",
                    signingProperties.getKeyAlias(),
                    certificate.getSubjectX500Principal().getName(),
                    certificate.getNotAfter());

        } catch (Exception e) {
            // Log as warning not error — signing is stubbed
            // until real certificate arrives
            log.warn("Signing keystore could not be loaded — " +
                    "signing will be skipped: {}", e.getMessage());
            this.privateKey = null;
            this.certificate = null;
        }
    }

    public void execute(ProcessingContext ctx) {

        String invoiceUuid = ctx.getInvoice().getInvoiceUuid();

        // If keystore not loaded, pass through with warning
        // This happens before real certificate is configured
        if (privateKey == null || certificate == null) {
            log.warn("Signing skipped — no keystore loaded — uuid: {}",
                    invoiceUuid);
            ctx.setSignedXml(ctx.getUnsignedXml());
            return;
        }

        try {
            // ── Parse unsigned XML into DOM ────────────────────────
            DocumentBuilderFactory dbf =
                    DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            DocumentBuilder db = dbf.newDocumentBuilder();

            byte[] xmlBytes = ctx.getUnsignedXml()
                    .getBytes(StandardCharsets.UTF_8);
            Document doc = db.parse(
                    new ByteArrayInputStream(xmlBytes));

            Element root = doc.getDocumentElement();

            // ── Create XMLSignature object ─────────────────────────
            // Base URI "" means the signature covers the whole document
            XMLSignature sig = new XMLSignature(
                    doc,
                    "",
                    XMLSignature.ALGO_ID_SIGNATURE_RSA_SHA256);

            // Append the Signature element to the Invoice root
            // (enveloped = inside the document)
            root.appendChild(sig.getElement());

            // ── Build transforms ───────────────────────────────────
            // Enveloped signature transform: exclude the
            // Signature element itself from the digest calculation
            Transforms transforms = new Transforms(doc);
            transforms.addTransform(
                    Transforms.TRANSFORM_ENVELOPED_SIGNATURE);

            // C14N transform: canonicalise the document for
            // consistent byte representation across parsers
            transforms.addTransform(
                    Transforms.TRANSFORM_C14N_OMIT_COMMENTS);

            // ── Add reference ──────────────────────────────────────
            // "" = whole document
            // SHA-256 digest
            sig.addDocument(
                    "",
                    transforms,
                    MessageDigestAlgorithm.ALGO_ID_DIGEST_SHA256);

            // ── Add certificate to KeyInfo ─────────────────────────
            // The receiver uses this to verify the signature
            sig.addKeyInfo(certificate);
            sig.addKeyInfo(certificate.getPublicKey());

            // ── Sign ───────────────────────────────────────────────
            sig.sign(privateKey);

            // ── Serialise signed document back to string ───────────
            TransformerFactory tf = TransformerFactory.newInstance();
            Transformer transformer = tf.newTransformer();
            transformer.setOutputProperty(
                    OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty(
                    OutputKeys.OMIT_XML_DECLARATION, "no");
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");

            StringWriter writer = new StringWriter();
            transformer.transform(
                    new DOMSource(doc),
                    new StreamResult(writer));

            String signedXml = writer.toString();
            ctx.setSignedXml(signedXml);

            log.info("XML signed successfully — uuid: {}, " +
                            "signed length: {} chars",
                    invoiceUuid, signedXml.length());

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("SIGNING_FAILED");
            ctx.setFailureReason(
                    "XMLDSig signing failed: " + e.getMessage());
            log.error("XMLDSig signing failed — uuid: {}",
                    invoiceUuid, e);
        }
    }
}