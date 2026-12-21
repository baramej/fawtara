package com.baramej.fawtara.controller;

import com.baramej.fawtara.dto.InvoiceRequest;
import com.baramej.fawtara.dto.InvoiceResponse;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.repository.InvoiceRepository;
import com.baramej.fawtara.security.AdminGuard;
import com.baramej.fawtara.service.OperatorActionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Operator actions — the owning client, or the Baramej admin key. */
@RestController
@RequestMapping("/api/v1/invoice/{uuid}")
@RequiredArgsConstructor
public class InvoiceActionController {

    private final OperatorActionService actions;
    private final InvoiceRepository invoiceRepository;

    @GetMapping("/actions")
    public Map<String, Object> allowed(@PathVariable String uuid, HttpServletRequest req) {
        authorize(req, uuid);
        return actions.describe(uuid);
    }

    @PostMapping("/hold")
    public OperatorActionService.Result hold(@PathVariable String uuid, @RequestBody(required = false) Map<String, String> b,
                                             HttpServletRequest req) {
        authorize(req, uuid);
        return actions.hold(uuid, b == null ? null : b.get("reason"), actor(req));
    }

    @PostMapping("/release")
    public OperatorActionService.Result release(@PathVariable String uuid, HttpServletRequest req) {
        authorize(req, uuid);
        return actions.release(uuid, actor(req));
    }

    @PostMapping("/cancel")
    public OperatorActionService.Result cancel(@PathVariable String uuid, @RequestBody Map<String, String> b,
                                               HttpServletRequest req) {
        authorize(req, uuid);
        String reason = b == null ? null : b.get("reason");
        if (reason == null || reason.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reason is required");
        return actions.cancel(uuid, reason, actor(req));
    }

    @PostMapping("/retry")
    public OperatorActionService.Result retry(@PathVariable String uuid, HttpServletRequest req) {
        authorize(req, uuid);
        return actions.retry(uuid, actor(req));
    }

    @PostMapping("/resubmit-tdd")
    public OperatorActionService.Result resubmitTdd(@PathVariable String uuid, HttpServletRequest req) {
        authorize(req, uuid);
        return actions.resubmitTdd(uuid, actor(req));
    }

    /** Correct & resend — body is a normal invoice request (same number allowed). */
    @PostMapping("/resubmit")
    public InvoiceResponse resubmit(@PathVariable String uuid, @Valid @RequestBody InvoiceRequest request,
                                    @RequestHeader(value = "X-Fawtara-Source", defaultValue = "API") String source,
                                    HttpServletRequest req) {
        Client client = authorize(req, uuid);
        return actions.correctAndResend(uuid, request, client, source, actor(req));
    }

    // ── helpers ──

    private Client authorize(HttpServletRequest req, String uuid) {
        Client client = (Client) req.getAttribute("authenticatedClient");
        if (client == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Invoice inv = invoiceRepository.findByInvoiceUuid(uuid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        if (!client.getClientId().equals(inv.getClientId()) && !isAdmin(req)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found");
        }
        return client;
    }

    private static boolean isAdmin(HttpServletRequest req) {
        try { AdminGuard.requireAdmin(req); return true; } catch (RuntimeException e) { return false; }
    }

    private static String actor(HttpServletRequest req) {
        Client c = (Client) req.getAttribute("authenticatedClient");
        String who = (isAdmin(req) ? "admin:" : "client:") + c.getClientId();
        String user = req.getHeader("X-Fawtara-User");
        return user == null || user.isBlank() ? who : who + "/" + user;
    }
}