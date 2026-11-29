package com.baramej.fawtara.smp;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.domain.SmpDocumentType;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.ClientSmpRegistration;
import com.baramej.fawtara.peppol.ParticipantLookupService;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ClientSmpRegistrationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Registers OUR CLIENTS (C1/C4) on the OTA central SMP — never touches our own AP entry
 * except through registerAp().
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ParticipantRegistrationService {

    private final ClientRepository clientRepository;
    private final ClientSmpRegistrationRepository registrationRepository;
    private final RelationshipRequestService relationshipService;
    private final OtaSmpClient smp;
    private final ParticipantLookupService lookup;
    private final PeppolProperties peppol;

    public record DocResult(String documentType, String status, Integer httpStatus, String error) {}
    public record Result(String clientId, String participantId, boolean allOk, List<DocResult> results) {}

    // ══ Register / update capabilities ═══════════════════════════

    public Result register(String clientId, Collection<SmpDocumentType> requested, String actor) {
        Client c = loadActive(clientId);
        String pid = participantId(c);

        Set<SmpDocumentType> docs = new LinkedHashSet<>();
        for (SmpDocumentType d : SmpDocumentType.values()) if (d.mandatory) docs.add(d);   // INVOICE, CREDIT_NOTE
        if (requested != null) requested.stream().filter(SmpDocumentType::isClientType).forEach(docs::add);

        OtaSmpClient.BusinessCard card = new OtaSmpClient.BusinessCard(
                c.getCompanyName(), c.getCompanyNameAr(), "OM",
                c.getOnboardedAt() != null ? c.getOnboardedAt().toLocalDate() : null);

        List<DocResult> results = new ArrayList<>();
        for (SmpDocumentType doc : docs) {
            ClientSmpRegistration reg = registrationRepository
                    .findByClientIdAndDocumentType(clientId, doc.name())
                    .orElseGet(() -> ClientSmpRegistration.builder()
                            .clientId(clientId).documentType(doc.name())
                            .documentTypeId(doc.fullId()).processId(doc.processId).build());
            try {
                OtaSmpClient.SmpResponse r = smp.putServiceMetadata(pid, doc, card);
                reg.setLastHttpStatus(r.status());
                if (r.ok()) {
                    reg.setStatus("REGISTERED");
                    reg.setRegisteredAt(LocalDateTime.now());
                    reg.setRemovedAt(null);
                    reg.setLastError(null);
                } else {
                    reg.setStatus("FAILED");
                    reg.setLastError("HTTP " + r.status() + ": " + abbreviate(r.body()));
                }
            } catch (SmpUnavailableException e) {
                reg.setStatus("FAILED");
                reg.setLastHttpStatus(null);
                reg.setLastError(e.getMessage());
            }
            registrationRepository.save(reg);
            results.add(new DocResult(doc.name(), reg.getStatus(), reg.getLastHttpStatus(), reg.getLastError()));
        }

        boolean allOk = results.stream().allMatch(r -> "REGISTERED".equals(r.status()));
        if (allOk) {
            c.setSmpRegistered(true);
            c.setSmpRegisteredAt(LocalDateTime.now());
            c.setParticipantScheme("0248");
            c.setParticipantId(pid);
            clientRepository.save(c);
            relationshipService.completeOpen(clientId, c.getVatin(), RelationshipRequestService.REGISTER_TYPES);
        }
        lookup.evict(pid);
        log.info("SMP registration — client {}, {} by {}: {}", clientId, pid, actor, results);
        return new Result(clientId, pid, allOk, results);
    }

    // ══ Remove one optional capability ═══════════════════════════

    public Result removeDocumentType(String clientId, SmpDocumentType doc, String actor) {
        if (doc.mandatory || !doc.isClientType()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    doc + " is mandatory for Oman taxpayers — deregister the participant instead");
        }
        Client c = load(clientId);
        String pid = participantId(c);
        ClientSmpRegistration reg = registrationRepository.findByClientIdAndDocumentType(clientId, doc.name())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, doc + " not registered"));

        OtaSmpClient.SmpResponse r = smp.deleteServiceMetadata(pid, doc);
        reg.setLastHttpStatus(r.status());
        if (r.ok() || r.notFound()) {
            reg.setStatus("REMOVED");
            reg.setRemovedAt(LocalDateTime.now());
            reg.setLastError(null);
        } else {
            reg.setLastError("HTTP " + r.status() + ": " + abbreviate(r.body()));
        }
        registrationRepository.save(reg);
        lookup.evict(pid);
        log.info("SMP capability removed — client {}, {} {} by {}: HTTP {}", clientId, pid, doc, actor, r.status());
        return new Result(clientId, pid, r.ok() || r.notFound(),
                List.of(new DocResult(doc.name(), reg.getStatus(), r.status(), reg.getLastError())));
    }

    // ══ Deregister participant (relationship ended / switched SP) ═

    public Result deregister(String clientId, String actor) {
        Client c = load(clientId);
        String pid = participantId(c);

        OtaSmpClient.SmpResponse r = smp.deleteParticipant(pid);
        boolean ok = r.ok() || r.notFound();
        List<DocResult> results = new ArrayList<>();
        for (ClientSmpRegistration reg : registrationRepository.findByClientIdOrderByIdAsc(clientId)) {
            if (ok) {
                reg.setStatus("REMOVED");
                reg.setRemovedAt(LocalDateTime.now());
                reg.setLastError(null);
            } else {
                reg.setLastError("Participant delete HTTP " + r.status() + ": " + abbreviate(r.body()));
            }
            reg.setLastHttpStatus(r.status());
            registrationRepository.save(reg);
            results.add(new DocResult(reg.getDocumentType(), reg.getStatus(), r.status(), reg.getLastError()));
        }
        if (ok) {
            c.setSmpRegistered(false);
            clientRepository.save(c);
            relationshipService.completeOpen(clientId, c.getVatin(), RelationshipRequestService.DEREGISTER_TYPES);
        }
        lookup.evict(pid);
        log.info("SMP deregistration — client {}, {} by {}: HTTP {}", clientId, pid, actor, r.status());
        return new Result(clientId, pid, ok, results);
    }

    public List<ClientSmpRegistration> registrations(String clientId) {
        load(clientId);
        return registrationRepository.findByClientIdOrderByIdAsc(clientId);
    }

    // ══ Our own AP — MLS receiving capability (SA §5.1.1) ════════

    public Result registerAp(String actor) {
        String pid = "0242:" + peppol.getMlsValue();
        OtaSmpClient.BusinessCard card = new OtaSmpClient.BusinessCard(
                "Business and Digital Technology Center LLC", "بارامج للتكنولوجيا الرقمية والأعمال", "OM", null);
        OtaSmpClient.SmpResponse r = smp.putServiceMetadata(pid, SmpDocumentType.MLS, card);
        log.info("AP MLS capability registered — {} by {}: HTTP {}", pid, actor, r.status());
        return new Result("AP", pid, r.ok(), List.of(new DocResult("MLS",
                r.ok() ? "REGISTERED" : "FAILED", r.status(), r.ok() ? null : abbreviate(r.body()))));
    }

    // ── helpers ───────────────────────────────────────────────────

    public static String participantId(Client c) {
        return "0248:" + c.getVatin();
    }

    private Client load(String clientId) {
        return clientRepository.findByClientId(clientId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found: " + clientId));
    }

    private Client loadActive(String clientId) {
        Client c = load(clientId);
        if (c.getVatin() == null || !c.getVatin().matches("^OM\\d{10}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Client has no valid Oman VATIN");
        }
        if (!"ACTIVE".equals(c.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Client is " + c.getStatus());
        }
        return c;
    }

    private static String abbreviate(String s) {
        return s == null ? "" : (s.length() > 500 ? s.substring(0, 500) + "…" : s);
    }
}