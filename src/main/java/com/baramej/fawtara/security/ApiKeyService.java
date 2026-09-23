package com.baramej.fawtara.security;

import com.baramej.fawtara.entity.ApiKey;
import com.baramej.fawtara.entity.Client;
import com.baramej.fawtara.repository.ApiKeyRepository;
import com.baramej.fawtara.repository.ClientRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class ApiKeyService {

    private final ApiKeyRepository apiKeyRepository;
    private final ClientRepository clientRepository;

    /**
     * Resolve an incoming raw API key to its client.
     * Returns empty if the key is invalid, revoked, or client is inactive.
     */
    @Transactional
    public Optional<Client> resolve(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) return Optional.empty();

        String hash = sha256(rawKey);
        Optional<ApiKey> keyOpt = apiKeyRepository
                .findByKeyHashAndStatus(hash, "ACTIVE");

        if (keyOpt.isEmpty()) {
            log.warn("API key not found or revoked — prefix: {}",
                    rawKey.length() > 12 ? rawKey.substring(0, 12) : "???");
            return Optional.empty();
        }

        ApiKey apiKey = keyOpt.get();

        // Check expiry
        if (apiKey.getExpiresAt() != null
                && apiKey.getExpiresAt().isBefore(LocalDateTime.now())) {
            log.warn("API key expired — clientId: {}", apiKey.getClientId());
            return Optional.empty();
        }

        // Update last used timestamp (async-safe, best effort)
        try {
            apiKeyRepository.updateLastUsed(hash, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("Failed to update lastUsedAt — non-fatal: {}", e.getMessage());
        }

        // Resolve client
        Optional<Client> clientOpt = clientRepository
                .findByClientId(apiKey.getClientId());

        if (clientOpt.isEmpty()) {
            log.error("API key points to missing client — clientId: {}",
                    apiKey.getClientId());
            return Optional.empty();
        }

        Client client = clientOpt.get();

        if (!"ACTIVE".equals(client.getStatus())) {
            log.warn("Client not active — clientId: {}, status: {}",
                    client.getClientId(), client.getStatus());
            return Optional.empty();
        }

        return Optional.of(client);
    }

    /**
     * Environment (PRODUCTION / SANDBOX) of an already-validated key.
     * Used to stamp the environment on invoices submitted with it.
     */
    public String environmentOf(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) return "PRODUCTION";
        return apiKeyRepository.findByKeyHashAndStatus(sha256(rawKey), "ACTIVE")
                .map(ApiKey::getEnvironment)
                .filter(e -> e != null && !e.isBlank())
                .orElse("PRODUCTION");
    }

    /**
     * Generate a new API key for a client.
     * Returns the raw key — this is the ONLY time it is visible.
     */
    @Transactional
    public String generate(String clientId, String environment, String createdBy) {
        // Format: fwt_live_<random32> or fwt_test_<random32>
        String env = "SANDBOX".equals(environment) ? "test" : "live";
        String random = generateSecureRandom(32);
        String rawKey = "fwt_" + env + "_" + random;
        String hash = sha256(rawKey);
        String prefix = rawKey.substring(0, 12);

        ApiKey key = new ApiKey();
        key.setKeyId(UUID.randomUUID().toString());
        key.setKeyHash(hash);
        key.setKeyPrefix(prefix);
        key.setClientId(clientId);
        key.setEnvironment(environment);
        key.setStatus("ACTIVE");
        key.setCreatedBy(createdBy);
        apiKeyRepository.save(key);

        log.info("API key generated — clientId: {}, env: {}, prefix: {}",
                clientId, environment, prefix);

        return rawKey; // returned ONCE, never stored
    }

    /**
     * Revoke all keys for a client (e.g. on suspend/offboard).
     */
    @Transactional
    public void revokeAll(String clientId) {
        apiKeyRepository.revokeAllForClient(clientId);
        log.info("All API keys revoked — clientId: {}", clientId);
    }

    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes("UTF-8"));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 failed", e);
        }
    }

    private String generateSecureRandom(int length) {
        SecureRandom rng = new SecureRandom();
        byte[] bytes = new byte[length];
        rng.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(bytes).substring(0, length);
    }
}