package com.baramej.fawtara.smp;

import com.baramej.fawtara.config.SlaProperties;
import com.baramej.fawtara.entity.RelationshipRequest;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.RelationshipRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Fawtara Portal taxpayer ↔ service-provider relationships (SA §3.2, §3.4).
 *  CONNECT / SWITCH_IN    → accepted on the portal → register on SMP within 3 working days
 *  DISCONNECT / SWITCH_OUT → deregister from SMP within 1 working day
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RelationshipRequestService {

    public static final Set<String> TYPES = Set.of("CONNECT", "DISCONNECT", "SWITCH_IN", "SWITCH_OUT");
    public static final Set<String> ACTIVE = Set.of("OPEN", "ACCEPTED", "OVERDUE");
    public static final Set<String> REGISTER_TYPES = Set.of("CONNECT", "SWITCH_IN");
    public static final Set<String> DEREGISTER_TYPES = Set.of("DISCONNECT", "SWITCH_OUT");

    private final RelationshipRequestRepository repository;
    private final ClientRepository clientRepository;
    private final SlaProperties sla;

    @Transactional
    public RelationshipRequest create(String vatin, String companyName, String type,
                                      LocalDateTime receivedAt, String portalReference,
                                      String notes, String actor) {
        if (vatin == null || !vatin.matches("^OM\\d{10}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "vatin must be OM + 10 digits");
        }
        if (type == null || !TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "requestType must be one of " + TYPES);
        }
        LocalDateTime received = receivedAt != null ? receivedAt : LocalDateTime.now();
        RelationshipRequest r = RelationshipRequest.builder()
                .requestId(UUID.randomUUID().toString())
                .vatin(vatin)
                .companyName(companyName)
                .requestType(type)
                .portalReference(portalReference)
                .receivedAt(received)
                .notes(notes)
                .createdBy(actor)
                .clientId(clientRepository.findAll().stream()
                        .filter(c -> vatin.equals(c.getVatin())).map(c -> c.getClientId()).findFirst().orElse(null))
                .build();
        // Termination is effective on receipt → deregistration clock starts now
        if (DEREGISTER_TYPES.contains(type)) {
            r.setDueAt(WorkingDays.addWorkingDays(received, sla.getDeregisterWorkingDays(), sla.getHolidays()));
        }
        log.info("Relationship request {} created — {} {} (due {})", r.getRequestId(), type, vatin, r.getDueAt());
        return repository.save(r);
    }

    /** SP accepted the request on the Fawtara Portal → relationship established → 3-working-day clock. */
    @Transactional
    public RelationshipRequest accept(String requestId, String actor) {
        RelationshipRequest r = load(requestId);
        if (!REGISTER_TYPES.contains(r.getRequestType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only CONNECT / SWITCH_IN requests are accepted");
        }
        if (!"OPEN".equals(r.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Request is " + r.getStatus());
        }
        LocalDateTime now = LocalDateTime.now();
        r.setAcceptedAt(now);
        r.setDueAt(WorkingDays.addWorkingDays(now, sla.getRegisterWorkingDays(), sla.getHolidays()));
        r.setStatus("ACCEPTED");
        r.setNotes(append(r.getNotes(), "Accepted by " + actor));
        return repository.save(r);
    }

    @Transactional
    public RelationshipRequest withdraw(String requestId, String reason, String actor) {
        RelationshipRequest r = load(requestId);
        if (!ACTIVE.contains(r.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Request is " + r.getStatus());
        }
        r.setStatus("WITHDRAWN");
        r.setCompletedAt(LocalDateTime.now());
        r.setNotes(append(r.getNotes(), "Withdrawn by " + actor + (reason != null ? ": " + reason : "")));
        return repository.save(r);
    }

    /** Called after a successful SMP register / deregister. */
    @Transactional
    public void completeOpen(String clientId, String vatin, Set<String> types) {
        List<RelationshipRequest> open = repository.findByVatinAndStatusInAndRequestTypeIn(vatin, ACTIVE, types);
        for (RelationshipRequest r : open) {
            r.setStatus("COMPLETED");
            r.setCompletedAt(LocalDateTime.now());
            if (r.getClientId() == null) r.setClientId(clientId);
            boolean late = r.getDueAt() != null && r.getCompletedAt().isAfter(r.getDueAt());
            r.setNotes(append(r.getNotes(), late ? "Completed AFTER the SLA deadline" : "Completed within SLA"));
            repository.save(r);
            log.info("Relationship request {} completed ({}){}", r.getRequestId(), r.getRequestType(), late ? " — LATE" : "");
        }
    }

    public List<RelationshipRequest> list(String status) {
        if (status == null || status.isBlank()) return repository.findAllByOrderByReceivedAtDesc();
        return repository.findByStatusInOrderByDueAtAsc(Set.of(status.toUpperCase()));
    }

    /** SLA watchdog — warn before the deadline, flag OVERDUE after it. */
    @Scheduled(fixedDelayString = "${fawtara.sla.check-interval-ms:1800000}", initialDelay = 60000)
    @Transactional
    public void checkDeadlines() {
        LocalDateTime now = LocalDateTime.now();
        for (RelationshipRequest r : repository.findActiveWithDeadline()) {
            if (now.isAfter(r.getDueAt())) {
                r.setStatus("OVERDUE");
                repository.save(r);
                log.error("SLA BREACH — relationship request {} ({} {}) was due {}",
                        r.getRequestId(), r.getRequestType(), r.getVatin(), r.getDueAt());
            } else if (r.getWarnedAt() == null && now.plusHours(sla.getWarnHoursBefore()).isAfter(r.getDueAt())) {
                r.setWarnedAt(now);
                repository.save(r);
                log.warn("SLA WARNING — relationship request {} ({} {}) due {}",
                        r.getRequestId(), r.getRequestType(), r.getVatin(), r.getDueAt());
            }
        }
    }

    private RelationshipRequest load(String requestId) {
        return repository.findByRequestId(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found: " + requestId));
    }

    private static String append(String notes, String line) {
        String stamp = LocalDateTime.now().withNano(0) + " — " + line;
        return notes == null || notes.isBlank() ? stamp : notes + "\n" + stamp;
    }
}