package com.baramej.fawtara.pipeline;

import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Builds a Resubmit (R) or Disregard (D) TDD from the original Submit TDD:
 * new TDD UUID (TDT-003), new issue date/time, new DocumentTypeCode.
 * Reported document content is unchanged — C6 links TDDs by Invoice UUID.
 */
@Component
public class TddRevisionService {

    private static final String TDD = "urn:peppol:schema:om-taxdata:1.0";
    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";

    public record Revised(String tddUuid, String xml) {}

    public Revised revise(String originalTddXml, String documentTypeCode) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document doc = dbf.newDocumentBuilder()
                .parse(new ByteArrayInputStream(originalTddXml.getBytes(StandardCharsets.UTF_8)));
        Element root = doc.getDocumentElement();

        String uuid = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String date = now.toLocalDate().toString();
        String time = String.format("%02d:%02d:%02dZ", now.getHour(), now.getMinute(), now.getSecond());

        setText(root, CBC, "UUID", uuid);
        setText(root, CBC, "IssueDate", date);
        setText(root, CBC, "IssueTime", time);
        setText(root, TDD, "DocumentTypeCode", documentTypeCode);

        Element rt = child(root, TDD, "ReportedTransaction");
        if (rt != null) {
            setText(rt, CBC, "IssueDate", date);
            setText(rt, CBC, "IssueTime", time);
        }

        var tf = TransformerFactory.newInstance().newTransformer();
        tf.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        StringWriter sw = new StringWriter();
        tf.transform(new DOMSource(doc), new StreamResult(sw));
        return new Revised(uuid, sw.toString());
    }

    private static void setText(Element parent, String ns, String local, String value) {
        Element e = child(parent, ns, local);
        if (e == null) throw new IllegalStateException("TDD element missing: " + local);
        e.setTextContent(value);
    }

    private static Element child(Element parent, String ns, String local) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && local.equals(e.getLocalName()) && ns.equals(e.getNamespaceURI())) {
                return e;
            }
        }
        return null;
    }
}