package com.baramej.fawtara.controller;

import com.baramej.fawtara.security.AdminGuard;
import com.baramej.fawtara.smp.ParticipantRegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Our own Access Point on the OTA SMP — admin only. Client registrations live in ClientController. */
@RestController
@RequestMapping("/api/v1/smp")
@RequiredArgsConstructor
public class SmpController {

    private final ParticipantRegistrationService registrationService;

    /** Register our MLS receiving capability under 0242:{mls-value} (SA §5.1.1). */
    @PostMapping("/register/ap")
    public ParticipantRegistrationService.Result registerAp(HttpServletRequest req) {
        var admin = AdminGuard.requireAdmin(req);
        return registrationService.registerAp(admin.getClientId());
    }
}