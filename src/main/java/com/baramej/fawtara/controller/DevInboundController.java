package com.baramej.fawtara.controller;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.inbound.InboundService;
import com.baramej.fawtara.security.AdminGuard;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/** Sandbox/test: inject a PINT invoice as if received over AS4 for receiver 0248:{vatin}. */
@RestController
@RequestMapping("/api/v1/dev/inbound")
@RequiredArgsConstructor
public class DevInboundController {

    private final PeppolProperties props;
    private final InboundService inboundService;

    @PostMapping(consumes = {"application/xml", "text/xml"})
    public Map<String, String> inject(@RequestBody String xml,
                                      @RequestParam String receiverVatin,
                                      @RequestParam(defaultValue = "0248:OM9999999999") String sender,
                                      HttpServletRequest req) throws Exception {
        if (!props.isMlsSimulatorEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        AdminGuard.requireAdmin(req);

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        var root = dbf.newDocumentBuilder()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        boolean cn = "CreditNote".equals(root.getLocalName());
        String docType = (cn ? "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2::CreditNote"
                : "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice")
                + "##urn:peppol:pint:billing-1@om-1::2.1";

        String uuid = inboundService.receive(new InboundService.Incoming(
                "sim-" + UUID.randomUUID(), UUID.randomUUID().toString(),
                "iso6523-actorid-upis::" + sender, "iso6523-actorid-upis::0248:" + receiverVatin,
                "iso6523-actorid-upis", "0248:" + receiverVatin,
                "peppol-doctype-wildcard::" + docType,
                "POPSIMULATOR", null,
                "iso6523-actorid-upis", "0242:999999", "999999",
                xml.getBytes(StandardCharsets.UTF_8), root));
        return Map.of("receivedUuid", uuid);
    }
}