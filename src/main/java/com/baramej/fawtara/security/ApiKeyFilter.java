package com.baramej.fawtara.security;

import com.baramej.fawtara.entity.Client;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;

@Component
@RequiredArgsConstructor
@Slf4j
public class ApiKeyFilter extends OncePerRequestFilter {

    private final ApiKeyService apiKeyService;

    // Paths that do NOT require an API key
    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/actuator/health",
            "/actuator/info",
            "/actuator/prometheus",
            "/as4"   // AS4 Peppol endpoint — secured by mTLS cert, not API key
    );

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain)
            throws ServletException, IOException {

        String path = request.getRequestURI();

        // Allow public paths
        if (isPublic(path)) {
            chain.doFilter(request, response);
            return;
        }

        // Extract API key from header
        String rawKey = request.getHeader("X-API-Key");

        if (rawKey == null || rawKey.isBlank()) {
            reject(response, 401, "Missing X-API-Key header");
            return;
        }

        Optional<Client> clientOpt = apiKeyService.resolve(rawKey);

        if (clientOpt.isEmpty()) {
            reject(response, 401, "Invalid or revoked API key");
            return;
        }

        // Store client in request attribute for controllers to read
        request.setAttribute("authenticatedClient", clientOpt.get());
        request.setAttribute("apiKeyEnvironment",
                apiKeyService.environmentOf(rawKey));
        log.debug("API key authenticated — client: {}, path: {}",
                clientOpt.get().getClientId(), path);

        chain.doFilter(request, response);
    }

    private boolean isPublic(String path) {
        return PUBLIC_PATHS.stream().anyMatch(path::startsWith);
    }

    private void reject(HttpServletResponse response,
                        int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(
                "{\"error\":\"" + message + "\",\"status\":" + status + "}");
    }
}