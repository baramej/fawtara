package com.baramej.fawtara.peppol;

import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.List;

@Component
public class MlsParser {

    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    private static final String CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";

    public MlsDocument parse(Element root) {
        if (root == null || !"ApplicationResponse".equals(root.getLocalName())) {
            throw new IllegalArgumentException("Not an ApplicationResponse: "
                    + (root == null ? "null" : root.getLocalName()));
        }
        Element docResp = child(root, CAC, "DocumentResponse");
        Element resp    = child(docResp, CAC, "Response");
        Element docRef  = child(docResp, CAC, "DocumentReference");
        Element sender  = child(root, CAC, "SenderParty");

        List<MlsDocument.Line> lines = new ArrayList<>();
        if (docResp != null) {
            for (Element lr : children(docResp, CAC, "LineResponse")) {
                Element lineRef = child(lr, CAC, "LineReference");
                Element lrResp  = child(lr, CAC, "Response");
                Element status  = child(lrResp, CAC, "Status");
                String reason   = text(child(status, CBC, "StatusReasonCode"));
                String desc     = text(child(lrResp, CBC, "Description"));
                if (desc == null) desc = text(child(status, CBC, "StatusReason"));
                lines.add(new MlsDocument.Line(text(child(lineRef, CBC, "LineID")), reason, desc));
            }
        }

        return new MlsDocument(
                text(child(root, CBC, "ID")),
                text(child(resp, CBC, "ResponseCode")),
                text(child(docRef, CBC, "ID")),
                text(child(resp, CBC, "Description")),
                text(child(sender, CBC, "EndpointID")),
                lines);
    }

    // ── DOM helpers (direct children only, namespace-aware) ───────

    private static Element child(Element parent, String ns, String local) {
        if (parent == null) return null;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && local.equals(e.getLocalName()) && ns.equals(e.getNamespaceURI())) {
                return e;
            }
        }
        return null;
    }

    private static List<Element> children(Element parent, String ns, String local) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && local.equals(e.getLocalName()) && ns.equals(e.getNamespaceURI())) {
                out.add(e);
            }
        }
        return out;
    }

    private static String text(Element e) {
        if (e == null) return null;
        String t = e.getTextContent();
        return t == null ? null : t.trim();
    }
}