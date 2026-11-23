package com.baramej.fawtara.validation;

import com.baramej.fawtara.domain.FindingEnums;
import com.baramej.fawtara.entity.InvoiceFinding;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.Xslt30Transformer;
import net.sf.saxon.s9api.XsltCompiler;
import net.sf.saxon.s9api.XsltExecutable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.stream.StreamSource;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Runs the OFFICIAL OTA / OpenPeppol Schematron XSLTs (bundled in src/main/resources/validation).
 * PINT-OM 1.0.1 billing + self-billing, OM-TDD 1.0. XsltExecutables are thread-safe and compiled once.
 */
@Component
@Slf4j
public class OfficialValidator {

    public enum Profile { BILLING, SELF_BILLING, TDD }

    public record Finding(String ruleId, String flag, String message, String location) {
        public boolean isFatal() { return flag == null || "fatal".equalsIgnoreCase(flag) || "error".equalsIgnoreCase(flag); }
    }

    public record Result(Profile profile, List<Finding> findings) {
        public long fatalCount() { return findings.stream().filter(Finding::isFatal).count(); }
        public boolean isValid() { return fatalCount() == 0; }
    }

    private static final String SVRL = "http://purl.oclc.org/dsdl/svrl";
    private static final String BASE = "validation/";

    private final Processor processor = new Processor(false);
    private final Map<Profile, List<XsltExecutable>> executables = new EnumMap<>(Profile.class);

    @PostConstruct
    public void init() {
        long t0 = System.currentTimeMillis();
        compile(Profile.BILLING,
                "pint-om/1.0.1/billing/PINT-UBL-validation-preprocessed.xslt",
                "pint-om/1.0.1/billing/PINT-jurisdiction-aligned-rules.xslt");
        compile(Profile.SELF_BILLING,
                "pint-om/1.0.1/selfbilling/PINT-UBL-validation-preprocessed.xslt",
                "pint-om/1.0.1/selfbilling/PINT-jurisdiction-aligned-rules.xslt");
        compile(Profile.TDD,
                "om-tdd/1.0/peppol-om-tdd.xslt");
        log.info("Official validation rules compiled (PINT-OM 1.0.1 billing/self-billing, OM-TDD 1.0) in {} ms",
                System.currentTimeMillis() - t0);
    }

    public Result validate(Profile profile, String xml) {
        List<Finding> out = new ArrayList<>();
        for (XsltExecutable exec : executables.get(profile)) {
            try {
                StringWriter svrl = new StringWriter();
                Xslt30Transformer t = exec.load30();
                t.transform(new StreamSource(new StringReader(xml)), processor.newSerializer(svrl));
                parseSvrl(svrl.toString(), out);
            } catch (Exception e) {
                // Not well-formed / engine error → one fatal finding, never "valid"
                out.add(new Finding("XML-PARSE", "fatal", "Validation engine error: " + e.getMessage(), null));
                break;
            }
        }
        return new Result(profile, out);
    }

    /** Validation result → finding rows (source set by the caller via replaceFindings). */
    public static List<InvoiceFinding> toInvoiceFindings(Result r) {
        List<InvoiceFinding> list = new ArrayList<>();
        for (Finding f : r.findings()) {
            list.add(InvoiceFinding.builder()
                    .severity(f.isFatal() ? FindingEnums.Severity.ERROR.name() : FindingEnums.Severity.WARNING.name())
                    .ruleId(f.ruleId())
                    .statusReasonCode(f.isFatal() ? "BV" : null)
                    .message(f.message())
                    .location(f.location())
                    .build());
        }
        return list;
    }

    // ── internals ─────────────────────────────────────────────────

    private void compile(Profile profile, String... paths) {
        try {
            XsltCompiler compiler = processor.newXsltCompiler();
            List<XsltExecutable> list = new ArrayList<>();
            for (String p : paths) {
                ClassPathResource res = new ClassPathResource(BASE + p);
                try (InputStream in = res.getInputStream()) {
                    list.add(compiler.compile(new StreamSource(in, res.getURL().toExternalForm())));
                }
            }
            executables.put(profile, list);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compile official validation rules for " + profile
                    + " — are the XSLTs in src/main/resources/" + BASE + "?", e);
        }
    }

    private static void parseSvrl(String svrl, List<Finding> out) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document doc = dbf.newDocumentBuilder()
                .parse(new ByteArrayInputStream(svrl.getBytes(StandardCharsets.UTF_8)));
        for (String tag : List.of("failed-assert", "successful-report")) {
            NodeList nodes = doc.getElementsByTagNameNS(SVRL, tag);
            for (int i = 0; i < nodes.getLength(); i++) {
                Element e = (Element) nodes.item(i);
                String id = e.getAttribute("id");
                String flag = e.getAttribute("flag");
                NodeList texts = e.getElementsByTagNameNS(SVRL, "text");
                String text = texts.getLength() > 0 ? texts.item(0).getTextContent().trim() : "";
                text = text.replaceFirst("^\\[[^\\]]+\\]\\s*-?\\s*", "");   // drop "[RULE-ID] - " prefix
                out.add(new Finding(id.isEmpty() ? "UNKNOWN" : id,
                        flag.isEmpty() ? "fatal" : flag,
                        text,
                        e.getAttribute("location")));
            }
        }
    }
}