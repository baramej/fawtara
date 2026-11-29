package com.baramej.fawtara.controller;

import com.baramej.fawtara.config.MinioProperties;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.imports.ImportRequest;
import com.baramej.fawtara.imports.ImportService;
import com.baramej.fawtara.inbound.ReceivedSnapshotService;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.storage.MinioService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Imports (SA §6.5) — client API. */
@RestController
@RequiredArgsConstructor
public class ImportController {

    private final ImportService importService;
    private final ReceivedDocumentRepository repo;
    private final ClientRepository clientRepository;
    private final ReceivedSnapshotService snapshots;
    private final MinioService minioService;
    private final MinioProperties minioProperties;

    /** Non-Peppol import (supplier invoice received by mail / paper / portal). */
    @PostMapping("/api/v1/imports")
    public Map<String, Object> create(@RequestBody ImportRequest req, HttpServletRequest http) throws Exception {
        Client c = client(http);
        Object env = http.getAttribute("apiKeyEnvironment");
        ReceivedDocument d = importService.createManual(c, req, env == null ? "PRODUCTION" : env.toString());
        return snapshots.summary(d);
    }

    /** Prefilled ImportRequest for a foreign invoice received over Peppol (or the last submitted one). */
    @GetMapping("/api/v1/received/{uuid}/import-draft")
    public ImportRequest draft(@PathVariable String uuid, HttpServletRequest http) throws Exception {
        return importService.draft(own(http, uuid));
    }

    /** Submit (first time → TDD S) or correct (→ TDD R) the import. */
    @PostMapping("/api/v1/received/{uuid}/import")
    public Map<String, Object> report(@PathVariable String uuid, @RequestBody ImportRequest req,
                                      HttpServletRequest http) throws Exception {
        Client c = client(http);
        own(http, uuid);
        return snapshots.summary(importService.report(c.getClientId(), uuid, req, "client:" + c.getClientId()));
    }

    /** The self-billed PINT we generated (never sent to the supplier). */
    @GetMapping("/api/v1/received/{uuid}/import-sb")
    public ResponseEntity<byte[]> selfBilled(@PathVariable String uuid, HttpServletRequest http) throws Exception {
        ReceivedDocument d = own(http, uuid);
        if (d.getSbPayloadKey() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No self-billed document yet");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + d.getSbNumber() + ".xml\"")
                .body(minioService.download(d.getSbPayloadKey(), minioProperties.getBucketXml()));
    }

    // ── Import profile (buyer address + importer customs ID) ──

    @GetMapping("/api/v1/imports/profile")
    public Map<String, Object> profile(HttpServletRequest http) {
        return profileOf(clientRepository.findByClientId(client(http).getClientId()).orElseThrow());
    }

    @PutMapping("/api/v1/imports/profile")
    public Map<String, Object> updateProfile(@RequestBody Map<String, String> b, HttpServletRequest http) {
        Client c = clientRepository.findByClientId(client(http).getClientId()).orElseThrow();
        if (b.containsKey("street")) c.setAddressStreet(b.get("street"));
        if (b.containsKey("additionalStreet")) c.setAddressAdditionalStreet(b.get("additionalStreet"));
        if (b.containsKey("city")) c.setAddressCity(b.get("city"));
        if (b.containsKey("postalZone")) c.setAddressPostalZone(b.get("postalZone"));
        if (b.containsKey("addressLine")) c.setAddressLine(b.get("addressLine"));
        if (b.containsKey("importerCustomsId")) c.setImporterCustomsId(b.get("importerCustomsId"));
        clientRepository.save(c);
        return profileOf(c);
    }

    private static Map<String, Object> profileOf(Client c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("street", c.getAddressStreet());
        m.put("additionalStreet", c.getAddressAdditionalStreet());
        m.put("city", c.getAddressCity());
        m.put("postalZone", c.getAddressPostalZone());
        m.put("addressLine", c.getAddressLine());
        m.put("importerCustomsId", c.getImporterCustomsId());
        return m;
    }

    private Client client(HttpServletRequest req) {
        Client c = (Client) req.getAttribute("authenticatedClient");
        if (c == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return c;
    }

    private ReceivedDocument own(HttpServletRequest req, String uuid) {
        String clientId = client(req).getClientId();
        return repo.findByReceivedUuid(uuid).filter(d -> clientId.equals(d.getClientId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
    }
}