package com.baramej.fawtara.controller;

import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.inbound.ReceivedSnapshotService;
import com.baramej.fawtara.repository.ClientRepository;
import com.baramej.fawtara.repository.ReceivedDocumentRepository;
import com.baramej.fawtara.security.AdminGuard;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Baramej back office: received-document metadata (amounts/status), never XML, names or lines. */
@RestController
@RequestMapping("/api/v1/admin/received")
@RequiredArgsConstructor
public class AdminReceivedController {

    private final ReceivedDocumentRepository repo;
    private final ClientRepository clientRepository;
    private final ReceivedSnapshotService snapshots;

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String clientId,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size,
                                    HttpServletRequest req) {
        AdminGuard.requireAdmin(req);
        var p = repo.adminSearch(clientId, PageRequest.of(page, Math.min(size, 200)));
        return Map.of("items", p.getContent().stream().map(snapshots::adminMeta).toList(),
                "page", p.getNumber(), "total", p.getTotalElements());
    }

    /** Set a client's delivery mode (e.g. ODOO for portal clients). */
    @PutMapping("/settings/{clientId}")
    public Map<String, Object> settings(@PathVariable String clientId, @RequestBody Map<String, String> body,
                                        HttpServletRequest req) {
        AdminGuard.requireAdmin(req);
        Client c = clientRepository.findByClientId(clientId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found"));
        Map<String, Object> out = ReceivedController.applySettings(c, body);
        clientRepository.save(c);
        return out;
    }
}