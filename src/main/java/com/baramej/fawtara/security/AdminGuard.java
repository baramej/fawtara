package com.baramej.fawtara.security;

import com.baramej.fawtara.entity.Client;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class AdminGuard {
    private AdminGuard() {}

    public static Client requireAdmin(HttpServletRequest req) {
        Client caller = (Client) req.getAttribute("authenticatedClient");
        if (caller == null || !"BARAMEJ_ADMIN".equals(caller.getVatin())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin access required");
        }
        return caller;
    }
}