package com.baramej.fawtara.imports;

import com.baramej.fawtara.config.ImportProperties;
import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.domain.FindingEnums;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.InvoiceFinding;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.inbound.ReceivedPushService;
import com.baramej.fawtara.messaging.OutboxService;
import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import com.baramej.fawtara.storage.MinioService;
import com.baramej.fawtara.validation.OfficialValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** SA §6.5 — imports: draft from a foreign invoice, build the self-billed PINT, schedule the TDD. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ImportService {

    private static final String CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    private static final ZoneId MUSCAT = ZoneId.of("Asia/Muscat");
    private static final Set<String> IN_FLIGHT = Set.of("SCHEDULED", "TDD_SENT");
    private static final Set<String> REASONS = Set.of("CAN", "VAT", "VAL", "QTY", "OTH");
    private static final Set<String> ID_SCHEMES = Set.of("CR", "TIN", "CID", "PASNUM", "OTHID");
    private static final Set<String> VAT_CATS = Set.of("S", "Z", "E", "O");

    private final ReceivedDocumentRepository receivedRepository;
    private final ClientRepository clientRepository;
    private final ImportSbBuilder builder;
    private final OfficialValidator validator;
    private final MinioService minioService;
    private final MinioProperties minioProperties;
    private final InvoiceLifecycleService lifecycle;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final ImportProperties props;
    private final ReceivedPushService push;
    private final ObjectMapper objectMapper;

    // ══ Detection (InboundProcessor) ══════════════════════════════

    /** A Peppol invoice is an import when the seller is not an Omani (0248) participant. */
    public boolean isForeignSeller(Element root) {
        Element party = child(child(root, CAC, "AccountingSupplierParty"), CAC, "Party");
        if (party == null) return false;
        Element ep = child(party, CBC, "EndpointID");
        String scheme = ep == null ? null : ep.getAttribute("schemeID");
        if (scheme != null && !scheme.isBlank() && !"0248".equals(scheme.trim())) return true;
        if (props.isForeignByCountry()) {
            String cc = text(child(child(child(party, CAC, "PostalAddress"), CAC, "Country"), CBC, "IdentificationCode"));
            return cc != null && !"OM".equalsIgnoreCase(cc);
        }
        return false;
    }

    public String guessType(Element root) {
        for (Element l : lines(root)) {
            Element item = child(l, CAC, "Item");
            if (item != null && (child(item, CAC, "OriginCountry") != null
                    || child(item, CAC, "CommodityClassification") != null)) return "GOODS";
        }
        return child(root, CAC, "Delivery") != null ? "GOODS" : "SERVICES";
    }

    // ══ Draft (prefill for the client) ═══════════════════════════

    public ImportRequest draft(ReceivedDocument d) throws Exception {
        if (d.getImportDetails() != null) return objectMapper.readValue(d.getImportDetails(), ImportRequest.class);
        if (d.getPayloadKey() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No document to draft from");
        Element root = parse(minioService.download(d.getPayloadKey(), minioProperties.getBucketXml()));
        boolean cn = "CreditNote".equals(root.getLocalName());

        Element party = child(child(root, CAC, "AccountingSupplierParty"), CAC, "Party");
        Element addr = child(party, CAC, "PostalAddress");
        Element pid = child(child(party, CAC, "PartyIdentification"), CBC, "ID");
        Element contact = child(party, CAC, "Contact");
        String legal = text(child(child(party, CAC, "PartyLegalEntity"), CBC, "RegistrationName"));
        String scheme = pid == null ? null : pid.getAttribute("schemeName");
        ImportRequest.Supplier supplier = new ImportRequest.Supplier(
                legal != null ? legal : text(child(child(party, CAC, "PartyName"), CBC, "Name")),
                text(child(addr, CBC, "StreetName")), text(child(addr, CBC, "AdditionalStreetName")),
                text(child(addr, CBC, "CityName")), text(child(addr, CBC, "PostalZone")),
                text(child(child(addr, CAC, "AddressLine"), CBC, "Line")),
                text(child(child(addr, CAC, "Country"), CBC, "IdentificationCode")),
                scheme != null && ID_SCHEMES.contains(scheme) ? scheme : "OTHID",
                text(pid), text(child(contact, CBC, "ElectronicMail")), text(child(contact, CBC, "Telephone")));

        List<ImportRequest.Line> lines = new ArrayList<>();
        for (Element l : lines(root)) {
            Element qty = child(l, CBC, cn ? "CreditedQuantity" : "InvoicedQuantity");
            Element item = child(l, CAC, "Item");
            Element hs = null;
            if (item != null) {
                for (Element c : children(item, CAC, "CommodityClassification")) {
                    Element code = child(c, CBC, "ItemClassificationCode");
                    if (code != null && "HS".equals(code.getAttribute("listID"))) hs = code;
                }
            }
            lines.add(new ImportRequest.Line(
                    text(child(item, CBC, "Name")), text(child(item, CBC, "Description")),
                    dec(text(qty)), qty == null ? null : qty.getAttribute("unitCode"),
                    dec(text(child(child(l, CAC, "Price"), CBC, "PriceAmount"))),
                    "S", new BigDecimal("5"),
                    text(child(child(item, CAC, "OriginCountry"), CBC, "IdentificationCode")),
                    text(hs), null));
        }

        Client client = d.getClientId() == null ? null : clientRepository.findByClientId(d.getClientId()).orElse(null);
        return new ImportRequest(
                d.getImportType() != null ? d.getImportType() : guessType(root), cn, null,
                text(child(root, CBC, "ID")), parseDate(text(child(root, CBC, "IssueDate"))), null,
                text(child(root, CBC, "DocumentCurrencyCode")), null,
                supplier, null, null, null, null,
                client != null ? client.getImporterCustomsId() : null,
                cn ? text(child(child(child(root, CAC, "BillingReference"), CAC, "InvoiceDocumentReference"), CBC, "ID")) : null,
                null, null, cn ? "OTH" : null, null, lines, null);
    }

    // ══ Non-Peppol import (POST /api/v1/imports) ═════════════════

    public ReceivedDocument createManual(Client client, ImportRequest req, String environment) throws Exception {
        List<String> errors = validate(req, client);
        if (!errors.isEmpty()) throw unprocessable(errors);

        String uuid = UUID.randomUUID().toString();
        String originalKey = null;
        if (req.originalPdfBase64() != null && !req.originalPdfBase64().isBlank()) {
            originalKey = minioService.uploadObject("import-original", client.getVatin(), uuid + ".pdf",
                    Base64.getMimeDecoder().decode(req.originalPdfBase64()), "application/pdf");
        }
        final String okKey = originalKey;
        boolean cn = Boolean.TRUE.equals(req.creditNote());
        LocalDateTime now = LocalDateTime.now();

        transactionTemplate.executeWithoutResult(tx -> {
            receivedRepository.save(ReceivedDocument.builder()
                    .receivedUuid(uuid)
                    .clientId(client.getClientId())
                    .environment(environment == null ? "PRODUCTION" : environment)
                    .sbdhInstanceId("manual-" + uuid)
                    .source("MANUAL")
                    .senderParticipant("0248:" + ImportSbBuilder.SUBSTITUTE_SELLER)
                    .receiverParticipant("0248:" + client.getVatin())
                    .receiverScheme("iso6523-actorid-upis")
                    .receiverValue("0248:" + client.getVatin())
                    .docKind(cn ? "CREDIT_NOTE" : "INVOICE")
                    .invoiceNumber(req.supplierInvoiceNumber())
                    .issueDate(req.supplierInvoiceDate())
                    .currencyCode(blank(req.currency()) ? "OMR" : req.currency().toUpperCase())
                    .sellerName(req.supplier().name())
                    .buyerVatin(client.getVatin())
                    .buyerName(client.getCompanyName())
                    .status("DELIVERED")
                    .deliveryChannel("MANUAL")
                    .deliveredAt(now)
                    .deliveryConfirmedAt(now)
                    .taxStatus("IMPORT_PENDING")
                    .isImport(true)
                    .importType(req.importType().toUpperCase())
                    .importStatus("ACTION_REQUIRED")
                    .originalAttachmentKey(okKey)
                    .build());
            lifecycle.note(uuid, "IMPORT_RECORDED", "client:" + client.getClientId(),
                    "Non-Peppol import from " + req.supplier().name() + " (" + req.supplier().countryCode() + ")"
                            + (req.supplierInvoiceNumber() != null ? ", supplier invoice " + req.supplierInvoiceNumber() : ""));
        });
        return report(client.getClientId(), uuid, req, "client:" + client.getClientId());
    }

    // ══ Report / correct (S, then R) ═════════════════════════════

    public ReceivedDocument report(String clientId, String receivedUuid, ImportRequest req, String actor) throws Exception {
        ReceivedDocument d = receivedRepository.findByReceivedUuid(receivedUuid)
                .filter(x -> clientId.equals(x.getClientId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
        if (!Boolean.TRUE.equals(d.getIsImport())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Not an import document");
        }
        if (!"DELIVERED".equals(d.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Document is " + d.getStatus());
        }
        if (IN_FLIGHT.contains(d.getTaxStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A TDD for this import is in progress — wait for the C5 MLS");
        }
        Client client = clientRepository.findByClientId(clientId).orElseThrow();
        List<String> errors = validate(req, client);
        if (!errors.isEmpty()) throw unprocessable(errors);

        boolean cn = Boolean.TRUE.equals(req.creditNote());
        String number = d.getSbNumber() != null ? d.getSbNumber()
                : (!blank(req.selfBilledNumber()) ? req.selfBilledNumber().trim() : nextNumber(cn));
        ImportSbBuilder.Output out = builder.build(toInput(req, client, number));

        // Official PINT-OM self-billing rules — blocking
        OfficialValidator.Result check = validator.validate(OfficialValidator.Profile.SELF_BILLING, out.xml());
        List<InvoiceFinding> findings = OfficialValidator.toInvoiceFindings(check);
        lifecycle.replaceFindings(receivedUuid, FindingEnums.Source.SYSTEM, findings);
        if (!check.isValid()) {
            transactionTemplate.executeWithoutResult(tx -> receivedRepository.lockByReceivedUuid(receivedUuid).ifPresent(x -> {
                x.setImportStatus("ACTION_REQUIRED");
                x.setErrorDetail(check.fatalCount() + " self-billed PINT rule(s) failed");
                receivedRepository.save(x);
            }));
            throw unprocessable(findings.stream().filter(f -> "ERROR".equals(f.getSeverity())).limit(8)
                    .map(f -> "[" + f.getRuleId() + "] " + f.getMessage()).toList());
        }

        String key = minioService.uploadObject("import-sb", client.getVatin(),
                receivedUuid + "-" + number.replaceAll("[^A-Za-z0-9._-]", "_") + ".xml",
                out.xml().getBytes(StandardCharsets.UTF_8), "application/xml");
        boolean resubmit = d.getTddUuid() != null;
        String tddMode = props.isReportTdd() ? (resubmit ? "R" : "S") : null;
        String details = detailsJson(req);

        transactionTemplate.executeWithoutResult(tx -> {
            ReceivedDocument x = receivedRepository.lockByReceivedUuid(receivedUuid).orElseThrow();
            x.setImportType(req.importType().toUpperCase());
            x.setImportDetails(details);
            x.setSbNumber(number);
            x.setSbUuidV5(out.invoiceUuidV5());
            x.setSbPayloadKey(key);
            x.setSbTaxAmount(out.tax());
            x.setSbTotalInclTax(out.taxInclusive());
            x.setErrorDetail(null);
            if ("MANUAL".equals(x.getSource())) {       // the self-billed doc IS the document
                x.setPayloadKey(key);
                x.setTotalExclTax(out.taxExclusive());
                x.setTotalTax(out.tax());
                x.setTotalInclTax(out.taxInclusive());
                x.setCurrencyCode("OMR");
            }
            if (tddMode == null) {
                x.setImportStatus("SB_ONLY");
                x.setTaxStatus("NOT_APPLICABLE");
            } else {
                x.setImportStatus("SUBMITTED");
                x.setTddRevision(tddMode);
                x.setTaxStatus("SCHEDULED");
                outboxService.enqueue(receivedUuid, Topics.INBOUND_TDD, client.getVatin(), receivedUuid);
            }
            receivedRepository.save(x);
            lifecycle.note(receivedUuid, resubmit ? "IMPORT_RESUBMITTED" : "IMPORT_SUBMITTED", actor,
                    "Self-billed " + out.typeCode() + " " + number + " (" + x.getImportType() + "), UUID "
                            + out.invoiceUuidV5() + ", VAT OMR " + out.tax()
                            + (tddMode != null ? " — TDD " + tddMode + " scheduled" : " — TDD reporting disabled"));
        });
        push.notifyUpdated(receivedUuid, "received.import_status");
        return receivedRepository.findByReceivedUuid(receivedUuid).orElseThrow();
    }

    // ══ Validation & mapping ═════════════════════════════════════

    public List<String> validate(ImportRequest req, Client client) {
        List<String> e = new ArrayList<>();
        if (req == null) return List.of("Request body is required");
        String type = req.importType() == null ? "" : req.importType().toUpperCase();
        if (!Set.of("GOODS", "SERVICES").contains(type)) e.add("importType must be GOODS or SERVICES");

        ImportRequest.Supplier s = req.supplier();
        if (s == null || blank(s.name())) e.add("supplier.name is required");
        if (s == null || blank(s.countryCode()) || s.countryCode().trim().length() != 2) {
            e.add("supplier.countryCode (ISO 3166 alpha-2) is required");
        } else if ("OM".equalsIgnoreCase(s.countryCode().trim())) {
            e.add("supplier.countryCode must not be OM for an import (IBR-160)");
        }
        if (s != null && !blank(s.idScheme()) && !ID_SCHEMES.contains(s.idScheme())) {
            e.add("supplier.idScheme must be one of CR, TIN, CID, PASNUM, OTHID");
        }

        String cur = blank(req.currency()) ? "OMR" : req.currency().toUpperCase();
        if (!"OMR".equals(cur) && (req.exchangeRate() == null || req.exchangeRate().signum() <= 0)) {
            e.add("exchangeRate (1 " + cur + " in OMR) is required");
        }

        if ("GOODS".equals(type)) {
            if (blank(req.customsDeclarationNumber())) e.add("customsDeclarationNumber (bayan) is required for GOODS (IBR-085)");
            if (req.importDate() == null) e.add("importDate is required for GOODS (IBR-085)");
            if (blank(req.incoterms())) e.add("incoterms is required for GOODS (IBR-085)");
            if (blank(req.importerCustomsId()) && blank(client.getImporterCustomsId())) {
                e.add("importerCustomsId (ICID) is required for GOODS (IBR-153) — or set it in the import profile");
            }
        }

        if (req.lines() == null || req.lines().isEmpty()) {
            e.add("At least one line is required");
        } else {
            for (int i = 0; i < req.lines().size(); i++) {
                ImportRequest.Line l = req.lines().get(i);
                String p = "lines[" + i + "].";
                if (blank(l.name())) e.add(p + "name is required");
                if (l.quantity() == null || l.quantity().signum() <= 0) e.add(p + "quantity must be > 0");
                if (l.unitPrice() == null || l.unitPrice().signum() < 0) e.add(p + "unitPrice must be ≥ 0");
                if (!blank(l.vatCategory()) && !VAT_CATS.contains(l.vatCategory().toUpperCase())) {
                    e.add(p + "vatCategory must be S, Z, E or O");
                }
                if ("GOODS".equals(type)) {
                    if (blank(l.hsCode()) || !l.hsCode().matches("\\d{12}")) e.add(p + "hsCode (12-digit Oman HS) is required for GOODS (IBR-079)");
                    if (blank(l.originCountry()) || l.originCountry().trim().length() != 2) e.add(p + "originCountry is required for GOODS (IBR-084)");
                }
            }
        }

        if (Boolean.TRUE.equals(req.creditNote())) {
            if (blank(req.precedingNumber())) e.add("precedingNumber (self-billed number being credited) is required for a credit note");
            if (blank(req.precedingReasonCode()) || !REASONS.contains(req.precedingReasonCode().toUpperCase())) {
                e.add("precedingReasonCode must be one of CAN, VAT, VAL, QTY, OTH");
            }
        }

        ImportRequest.Address a = req.buyerAddress();
        String street = first(a == null ? null : a.street(), client.getAddressStreet());
        String city = first(a == null ? null : a.city(), client.getAddressCity());
        String zip = first(a == null ? null : a.postalZone(), client.getAddressPostalZone());
        if (blank(street) || blank(city) || blank(zip)) {
            e.add("Buyer address (street, city, postal zone) is required (IBR-019) — send buyerAddress or set the import profile");
        }
        return e;
    }

    private ImportSbBuilder.Input toInput(ImportRequest req, Client client, String number) {
        String cur = blank(req.currency()) ? "OMR" : req.currency().toUpperCase();
        BigDecimal rate = "OMR".equals(cur) ? BigDecimal.ONE : req.exchangeRate();
        boolean goods = "GOODS".equalsIgnoreCase(req.importType());

        List<ImportSbBuilder.Line> lines = req.lines().stream().map(l -> new ImportSbBuilder.Line(
                l.name(), l.description(), l.quantity(), l.unitCode(),
                l.unitPrice().multiply(rate).setScale(3, RoundingMode.HALF_UP),     // OMR, baisa
                blank(l.vatCategory()) ? "S" : l.vatCategory().toUpperCase(), l.vatRate(),
                goods ? upper(l.originCountry()) : null, goods ? l.hsCode() : null, l.exemptionReason())).toList();

        ImportRequest.Supplier s = req.supplier();
        ImportSbBuilder.Party seller = new ImportSbBuilder.Party(s.name(), s.street(), s.additionalStreet(), s.city(),
                s.postalZone(), s.addressLine(), s.countryCode().trim().toUpperCase(),
                blank(s.idScheme()) ? "OTHID" : s.idScheme(), s.id(), s.email(), s.phone());

        ImportRequest.Address a = req.buyerAddress();
        String street = first(a == null ? null : a.street(), client.getAddressStreet());
        String city = first(a == null ? null : a.city(), client.getAddressCity());
        ImportSbBuilder.Party buyer = new ImportSbBuilder.Party(client.getCompanyName(),
                street,
                first(first(a == null ? null : a.additionalStreet(), client.getAddressAdditionalStreet()), city),
                city,
                first(a == null ? null : a.postalZone(), client.getAddressPostalZone()),
                first(first(a == null ? null : a.addressLine(), client.getAddressLine()), street),
                "OM", null, null, client.getContactEmail(), client.getContactPhone());

        LocalDate issue = req.issueDate() != null ? req.issueDate()
                : (goods && req.importDate() != null ? req.importDate() : LocalDate.now(MUSCAT));
        String note = "OMR".equals(cur) ? req.note()
                : join(req.note(), "Amounts converted from " + cur + " at " + rate.stripTrailingZeros().toPlainString() + " OMR");

        String precedingUuid = req.precedingUuid();
        if (precedingUuid == null && req.precedingNumber() != null) {
            precedingUuid = receivedRepository.findFirstByClientIdAndSbNumber(client.getClientId(), req.precedingNumber())
                    .map(ReceivedDocument::getSbUuidV5).orElse(null);
        }

        return new ImportSbBuilder.Input(goods ? "GOODS" : "SERVICES", Boolean.TRUE.equals(req.creditNote()),
                number, issue, LocalTime.now(MUSCAT).format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                seller, buyer, client.getVatin(),
                req.customsDeclarationNumber(), req.importDate(), upper(req.incoterms()),
                first(req.importerCustomsId(), client.getImporterCustomsId()),
                req.supplierInvoiceNumber(), req.supplierInvoiceDate(),
                req.precedingNumber(), req.precedingDate(), precedingUuid, upper(req.precedingReasonCode()),
                note, lines);
    }

    private String nextNumber(boolean cn) {
        return String.format("%s-%d-%06d", cn ? props.getCreditPrefix() : props.getNumberPrefix(),
                LocalDate.now(MUSCAT).getYear(), receivedRepository.nextImportSeq());
    }

    private String detailsJson(ImportRequest req) {
        ObjectNode n = objectMapper.valueToTree(req);
        n.remove("originalPdfBase64");
        return n.toString();
    }

    private static ResponseStatusException unprocessable(List<String> errors) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, String.join("; ", errors));
    }

    // ── DOM helpers ───────────────────────────────────────────────

    private static Element parse(byte[] xml) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement();
    }

    private static List<Element> lines(Element root) {
        List<Element> r = new ArrayList<>(children(root, CAC, "InvoiceLine"));
        r.addAll(children(root, CAC, "CreditNoteLine"));
        return r;
    }

    private static List<Element> children(Element p, String ns, String name) {
        List<Element> r = new ArrayList<>();
        if (p == null) return r;
        for (Node n = p.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && ns.equals(e.getNamespaceURI()) && name.equals(e.getLocalName())) r.add(e);
        }
        return r;
    }

    private static Element child(Element p, String ns, String name) {
        List<Element> c = children(p, ns, name);
        return c.isEmpty() ? null : c.get(0);
    }

    private static String text(Element e) {
        if (e == null) return null;
        String t = e.getTextContent().trim();
        return t.isEmpty() ? null : t;
    }

    private static BigDecimal dec(String s) {
        try { return s == null ? null : new BigDecimal(s); } catch (Exception e) { return null; }
    }

    private static LocalDate parseDate(String s) {
        try { return s == null ? null : LocalDate.parse(s.substring(0, 10)); } catch (Exception e) { return null; }
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static String first(String a, String b) { return blank(a) ? b : a; }
    private static String upper(String s) { return s == null ? null : s.trim().toUpperCase(); }
    private static String join(String a, String b) { return blank(a) ? b : a + ". " + b; }
}