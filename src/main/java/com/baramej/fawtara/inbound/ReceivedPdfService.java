package com.baramej.fawtara.inbound;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.pdf.PdfInvoiceService;
import com.baramej.fawtara.storage.MinioService;
import com.baramej.fawtara.tdd.ReceivedInvoiceExtractor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ReceivedPdfService {

    private static final String CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";

    private final MinioService minioService;
    private final MinioProperties minioProperties;
    private final ReceivedInvoiceExtractor extractor;
    private final PdfInvoiceService pdfInvoiceService;

    public byte[] pdf(ReceivedDocument d) throws Exception {
        byte[] xml = minioService.download(d.getPayloadKey(), minioProperties.getBucketXml());
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Element root = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement();

        // 1. Seller's own visual (AdditionalDocumentReference/Attachment/EmbeddedDocumentBinaryObject)
        NodeList bins = root.getElementsByTagNameNS(CBC, "EmbeddedDocumentBinaryObject");
        for (int i = 0; i < bins.getLength(); i++) {
            Element b = (Element) bins.item(i);
            if ("application/pdf".equalsIgnoreCase(b.getAttribute("mimeCode"))) {
                return Base64.getMimeDecoder().decode(b.getTextContent().trim());
            }
        }

        if (d.getOriginalAttachmentKey() != null) {          // manual import: the supplier's own PDF
            return minioService.download(d.getOriginalAttachmentKey(), minioProperties.getBucketXml());
        }
        if (d.getPayloadKey() == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Document not available yet");
        }

        // 2. Render from the UBL
        Invoice inv = extractor.extractForTdd(root);
        inv.setInvoiceUuid(d.getReceivedUuid());
        return pdfInvoiceService.generatePdf(inv, lines(root, d.getReceivedUuid()), null);
    }

    private List<InvoiceLine> lines(Element root, String uuid) {
        boolean cn = "CreditNote".equals(root.getLocalName());
        List<InvoiceLine> out = new ArrayList<>();
        for (Element l : children(root, CAC, cn ? "CreditNoteLine" : "InvoiceLine")) {
            Element qty = child(l, CBC, cn ? "CreditedQuantity" : "InvoicedQuantity");
            Element item = child(l, CAC, "Item");
            Element tax = item == null ? null : child(item, CAC, "ClassifiedTaxCategory");
            Element price = child(l, CAC, "Price");
            BigDecimal net = dec(child(l, CBC, "LineExtensionAmount"));
            BigDecimal rate = tax == null ? null : dec(child(tax, CBC, "Percent"));
            out.add(InvoiceLine.builder()
                    .invoiceUuid(uuid)
                    .lineId(text(child(l, CBC, "ID")))
                    .quantity(dec(qty))
                    .unitCode(qty == null ? null : qty.getAttribute("unitCode"))
                    .lineNetAmount(net)
                    .unitPrice(price == null ? null : dec(child(price, CBC, "PriceAmount")))
                    .itemName(item == null ? null : text(child(item, CBC, "Name")))
                    .itemDescription(item == null ? null : text(child(item, CBC, "Description")))
                    .vatCategoryCode(tax == null ? null : text(child(tax, CBC, "ID")))
                    .vatRate(rate)
                    .vatAmount(net != null && rate != null
                            ? net.multiply(rate).divide(BigDecimal.valueOf(100), 3, RoundingMode.HALF_UP) : null)
                    .build());
        }
        return out;
    }

    private static List<Element> children(Element p, String ns, String name) {
        List<Element> r = new ArrayList<>();
        for (Node n = p.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && ns.equals(e.getNamespaceURI()) && name.equals(e.getLocalName())) r.add(e);
        }
        return r;
    }
    private static Element child(Element p, String ns, String name) {
        List<Element> c = children(p, ns, name);
        return c.isEmpty() ? null : c.get(0);
    }
    private static String text(Element e) { return e == null ? null : e.getTextContent().trim(); }
    private static BigDecimal dec(Element e) {
        try { return e == null ? null : new BigDecimal(e.getTextContent().trim()); } catch (Exception x) { return null; }
    }
}