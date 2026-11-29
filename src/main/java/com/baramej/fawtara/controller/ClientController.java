package com.baramej.fawtara.controller;

import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.security.ApiKeyService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/clients")
@RequiredArgsConstructor
@Slf4j
public class ClientController {

    private final ClientRepository clientRepository;
    private final ApiKeyService apiKeyService;
    private final com.baramej.fawtara.smp.ParticipantRegistrationService registrationService;


    // ── List all clients (Admin only) ─────────────────────────
    @GetMapping
    public List<Client> listClients(HttpServletRequest req) {
        requireAdmin(req);
        return clientRepository.findAll();
    }

    // ── Get single client ──────────────────────────────────────
    @GetMapping("/{clientId}")
    public Client getClient(@PathVariable String clientId,
                            HttpServletRequest req) {
        requireAdmin(req);
        return clientRepository.findByClientId(clientId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Client not found: " + clientId));
    }

    // ── Create client (onboarding) ─────────────────────────────
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createClient(
            @RequestBody Map<String, String> body,
            HttpServletRequest req) {
        requireAdmin(req);

        String vatin = body.get("vatin");
        String crNumber = body.get("crNumber");

        if (clientRepository.existsByVatin(vatin)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Client with VATIN already exists: " + vatin);
        }
        if (clientRepository.existsByCrNumber(crNumber)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Client with CR number already exists: " + crNumber);
        }

        String clientId = UUID.randomUUID().toString();
        String scheme   = "0248";   // Oman VAT registrants (SA §10.3.1)

        Client client = new Client();
        client.setClientId(clientId);
        client.setCompanyName(body.get("companyName"));
        client.setCompanyNameAr(body.get("companyNameAr"));
        client.setCrNumber(crNumber);
        client.setVatin(vatin);
        client.setParticipantScheme(scheme);
        client.setParticipantId(scheme + ":" + vatin);
        client.setContactEmail(body.get("contactEmail"));
        client.setContactPhone(body.get("contactPhone"));
        client.setContactName(body.get("contactName"));
        client.setTaxAuthorityId(body.get("taxAuthorityId"));
        client.setStatus("ACTIVE");
        client.setOnboardedBy(getAdminClientId(req));
        clientRepository.save(client);

        // Generate production API key
        String prodKey = apiKeyService.generate(
                clientId, "PRODUCTION", getAdminClientId(req));

        // Generate sandbox API key
        String sandboxKey = apiKeyService.generate(
                clientId, "SANDBOX", getAdminClientId(req));

        log.info("Client created — clientId: {}, vatin: {}, company: {}",
                clientId, vatin, client.getCompanyName());

        return Map.of(
                "clientId",         clientId,
                "companyName",      client.getCompanyName(),
                "vatin",            vatin,
                "participantId",    client.getParticipantId(),
                "status",           "ACTIVE",
                "productionApiKey", prodKey,    // shown ONCE
                "sandboxApiKey",    sandboxKey, // shown ONCE
                "message",          "Save these API keys — they will not be shown again"
        );
    }

    // ── Update client ──────────────────────────────────────────
    @PutMapping("/{clientId}")
    public Client updateClient(@PathVariable String clientId,
                               @RequestBody Map<String, String> body,
                               HttpServletRequest req) {
        requireAdmin(req);
        Client client = clientRepository.findByClientId(clientId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Client not found"));

        if (body.containsKey("companyName"))   client.setCompanyName(body.get("companyName"));
        if (body.containsKey("companyNameAr")) client.setCompanyNameAr(body.get("companyNameAr"));
        if (body.containsKey("contactEmail"))  client.setContactEmail(body.get("contactEmail"));
        if (body.containsKey("contactPhone"))  client.setContactPhone(body.get("contactPhone"));
        if (body.containsKey("contactName"))   client.setContactName(body.get("contactName"));
        if (body.containsKey("notes"))         client.setNotes(body.get("notes"));
        if (body.containsKey("status"))        client.setStatus(body.get("status"));
        if (body.containsKey("taxAuthorityId")) client.setTaxAuthorityId(body.get("taxAuthorityId"));

        return clientRepository.save(client);
    }

    // ── Register client on Peppol SMP ─────────────────────────
    // ── SMP: register / update receiving capabilities ─────────
    // body: {"documentTypes": ["INVOICE","CREDIT_NOTE","SB_INVOICE","SB_CREDIT_NOTE"]}
    // INVOICE + CREDIT_NOTE are always included (mandatory).
    @PostMapping("/{clientId}/smp/register")
    public com.baramej.fawtara.smp.ParticipantRegistrationService.Result registerSmp(
            @PathVariable String clientId,
            @RequestBody(required = false) Map<String, List<String>> body,
            HttpServletRequest req) {
        requireAdmin(req);
        List<com.baramej.fawtara.domain.SmpDocumentType> docs = new java.util.ArrayList<>();
        if (body != null && body.get("documentTypes") != null) {
            for (String d : body.get("documentTypes")) {
                try {
                    docs.add(com.baramej.fawtara.domain.SmpDocumentType.valueOf(d.trim().toUpperCase()));
                } catch (IllegalArgumentException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown document type: " + d);
                }
            }
        }
        return registrationService.register(clientId, docs, getAdminClientId(req));
    }

    // ── SMP: current registrations ─────────────────────────────
    @GetMapping("/{clientId}/smp")
    public List<com.baramej.fawtara.entity.ClientSmpRegistration> smpRegistrations(
            @PathVariable String clientId, HttpServletRequest req) {
        requireAdmin(req);
        return registrationService.registrations(clientId);
    }

    // ── SMP: remove one optional capability (SB_INVOICE / SB_CREDIT_NOTE) ─
    @DeleteMapping("/{clientId}/smp/document-types/{documentType}")
    public com.baramej.fawtara.smp.ParticipantRegistrationService.Result removeDocumentType(
            @PathVariable String clientId, @PathVariable String documentType, HttpServletRequest req) {
        requireAdmin(req);
        com.baramej.fawtara.domain.SmpDocumentType doc;
        try {
            doc = com.baramej.fawtara.domain.SmpDocumentType.valueOf(documentType.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown document type: " + documentType);
        }
        return registrationService.removeDocumentType(clientId, doc, getAdminClientId(req));
    }

    // ── SMP: deregister participant (relationship ended / SP switch) ─
    @DeleteMapping("/{clientId}/smp/deregister")
    public com.baramej.fawtara.smp.ParticipantRegistrationService.Result deregisterSmp(
            @PathVariable String clientId, HttpServletRequest req) {
        requireAdmin(req);
        return registrationService.deregister(clientId, getAdminClientId(req));
    }

    // ── Rotate API key ─────────────────────────────────────────
    @PostMapping("/{clientId}/apikey/rotate")
    public Map<String, String> rotateKey(
            @PathVariable String clientId,
            @RequestParam(defaultValue = "PRODUCTION") String environment,
            HttpServletRequest req) {
        requireAdmin(req);
        clientRepository.findByClientId(clientId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Client not found"));

        String newKey = apiKeyService.generate(
                clientId, environment, getAdminClientId(req));

        log.info("API key rotated — clientId: {}, env: {}", clientId, environment);
        return Map.of(
                "newApiKey",   newKey,
                "environment", environment,
                "message",     "Save this key — it will not be shown again"
        );
    }

    // ── Suspend / Offboard client ──────────────────────────────
    @PostMapping("/{clientId}/suspend")
    public Map<String, String> suspendClient(
            @PathVariable String clientId,
            HttpServletRequest req) {
        requireAdmin(req);
        Client client = clientRepository.findByClientId(clientId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Client not found"));
        client.setStatus("SUSPENDED");
        clientRepository.save(client);
        apiKeyService.revokeAll(clientId);
        log.info("Client suspended — clientId: {}", clientId);
        return Map.of("status", "SUSPENDED", "clientId", clientId);
    }

    // ── Helpers ────────────────────────────────────────────────

    /**
     * Admin check — only our own Baramej admin API key can call these.
     * The admin client has VATIN = BARAMEJ_ADMIN in the clients table.
     */
    private void requireAdmin(HttpServletRequest req) {
        Client caller = (Client) req.getAttribute("authenticatedClient");
        if (caller == null || !"BARAMEJ_ADMIN".equals(caller.getVatin())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Admin access required");
        }
    }

    private String getAdminClientId(HttpServletRequest req) {
        Client caller = (Client) req.getAttribute("authenticatedClient");
        return caller != null ? caller.getClientId() : "system";
    }
}