package com.baramej.fawtara.inbound;

import com.baramej.fawtara.entity.ReceivedDocument;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.service.InvoiceLifecycleService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * Buyer's business decision. Not a Peppol message (the MLS is transport-level and already sent),
 * not affecting the role-02 TDD. A dispute/rejection is resolved by the seller's credit note.
 */
@Service
@RequiredArgsConstructor
public class ReceivedBusinessService {

    private static final Set<String> FINAL = Set.of("ACCEPTED", "REJECTED");

    private final ReceivedDocumentRepository receivedRepository;
    private final InvoiceLifecycleService lifecycle;
    private final ReceivedPushService push;

    @Transactional
    public ReceivedDocument decide(String clientId, String receivedUuid, String decision,
                                   String note, String reasonCode, String actor) {
        ReceivedDocument d = receivedRepository.lockByReceivedUuid(receivedUuid)
                .filter(x -> clientId.equals(x.getClientId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));

        if (!"DELIVERED".equals(d.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Document is " + d.getStatus() + " — not delivered");
        }
        if (FINAL.contains(d.getBusinessStatus())) {
            if (d.getBusinessStatus().equals(decision)) return d;   // idempotent
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Already " + d.getBusinessStatus());
        }
        if (!"ACCEPTED".equals(decision) && (note == null || note.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A note is required to " + decision.toLowerCase());
        }

        String from = d.getBusinessStatus();
        d.setBusinessStatus(decision);
        d.setBusinessNote(note);
        d.setBusinessReasonCode(reasonCode);
        d.setBusinessUpdatedAt(LocalDateTime.now());
        receivedRepository.save(d);
        lifecycle.note(receivedUuid, "BUSINESS_" + decision, actor,
                from + " → " + decision + (reasonCode != null ? " [" + reasonCode + "]" : "")
                        + (note != null ? " — " + note : ""));
        push.notifyUpdated(receivedUuid, "received.business_status");
        return d;
    }
}