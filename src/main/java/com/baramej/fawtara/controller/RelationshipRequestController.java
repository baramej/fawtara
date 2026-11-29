package com.baramej.fawtara.controller;

import com.baramej.fawtara.entity.RelationshipRequest;
import com.baramej.fawtara.security.AdminGuard;
import com.baramej.fawtara.smp.RelationshipRequestService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Fawtara Portal relationship requests, recorded by Baramej staff — admin only. */
@RestController
@RequestMapping("/api/v1/relationship-requests")
@RequiredArgsConstructor
public class RelationshipRequestController {

    private final RelationshipRequestService service;

    @GetMapping
    public List<RelationshipRequest> list(@RequestParam(required = false) String status, HttpServletRequest req) {
        AdminGuard.requireAdmin(req);
        return service.list(status);
    }

    /** body: {vatin, companyName, requestType, receivedAt?, portalReference?, notes?} */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RelationshipRequest create(@RequestBody Map<String, String> body, HttpServletRequest req) {
        var admin = AdminGuard.requireAdmin(req);
        LocalDateTime received = body.get("receivedAt") != null && !body.get("receivedAt").isBlank()
                ? LocalDateTime.parse(body.get("receivedAt").replace(' ', 'T')) : null;
        return service.create(body.get("vatin"), body.get("companyName"),
                body.get("requestType") == null ? null : body.get("requestType").toUpperCase(),
                received, body.get("portalReference"), body.get("notes"), admin.getClientId());
    }

    @PostMapping("/{requestId}/accept")
    public RelationshipRequest accept(@PathVariable String requestId, HttpServletRequest req) {
        var admin = AdminGuard.requireAdmin(req);
        return service.accept(requestId, admin.getClientId());
    }

    @PostMapping("/{requestId}/withdraw")
    public RelationshipRequest withdraw(@PathVariable String requestId,
                                        @RequestBody(required = false) Map<String, String> body,
                                        HttpServletRequest req) {
        var admin = AdminGuard.requireAdmin(req);
        return service.withdraw(requestId, body != null ? body.get("reason") : null, admin.getClientId());
    }
}