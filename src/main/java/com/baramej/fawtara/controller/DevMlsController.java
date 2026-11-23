package com.baramej.fawtara.controller;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.pipeline.MlsService;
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

/**
 * Sandbox/test only — inject an MLS as if received over AS4.
 * Enabled by fawtara.peppol.mls-simulator-enabled, admin API key required.
 */
@RestController
@RequestMapping("/api/v1/dev/mls")
@RequiredArgsConstructor
public class DevMlsController {

    private final PeppolProperties props;
    private final MlsService mlsService;

    @PostMapping(consumes = {"application/xml", "text/xml"})
    public Map<String, String> inject(@RequestBody String xml,
                                      @RequestHeader(value = "X-Sender-AP", defaultValue = "POPSIMULATOR") String senderAp,
                                      HttpServletRequest req) throws Exception {
        if (!props.isMlsSimulatorEnabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        Client caller = (Client) req.getAttribute("authenticatedClient");
        if (caller == null || !"BARAMEJ_ADMIN".equals(caller.getVatin())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin access required");
        }
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        var root = dbf.newDocumentBuilder()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .getDocumentElement();
        String sbdhId = UUID.randomUUID().toString();
        mlsService.onMlsReceived(root, sbdhId, senderAp, "simulator");
        return Map.of("status", "processed", "mlsTransmissionId", sbdhId);
    }
}