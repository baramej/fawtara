package com.baramej.fawtara.peppol;

import com.baramej.fawtara.config.PeppolProperties;
import com.baramej.fawtara.pipeline.TransientFailureException;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.smpclient.peppol.SMPClientReadOnly;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * "Is this participant on Peppol?" — SML (DNS NAPTR) + SMP service group.
 * Not registered = DNS name does not exist / SMP 404.
 * Anything else (timeouts, SMP 5xx) = TransientFailureException → caller retries.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ParticipantLookupService {

    public enum Result { REGISTERED, NOT_REGISTERED }

    private static final PeppolIdentifierFactory IDF = PeppolIdentifierFactory.INSTANCE;

    private final PeppolNetwork network;
    private final PeppolProperties props;

    private record Cached(Result result, long expiresAt) {}
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    /** @param participantId "scheme:value", e.g. 0248:OM1100005523 */
    public Result lookup(String participantId) {
        long now = System.currentTimeMillis();
        Cached c = cache.get(participantId);
        if (c != null && c.expiresAt() > now) return c.result();

        Result r = doLookup(participantId);
        long ttlMin = r == Result.REGISTERED ? props.getLookupCacheMinutes() : props.getLookupNegativeCacheMinutes();
        cache.put(participantId, new Cached(r, now + ttlMin * 60_000L));
        log.info("Peppol lookup — {} → {}", participantId, r);
        return r;
    }

    public void evict(String participantId) {
        cache.remove(participantId);
    }

    private Result doLookup(String participantId) {
        IParticipantIdentifier pid = IDF.createParticipantIdentifierWithDefaultScheme(participantId);
        if (pid == null) return Result.NOT_REGISTERED;

        SMPClientReadOnly client;
        try {
            client = network.smpClient(pid);              // DNS NAPTR via SML
        } catch (Exception e) {
            if (isNotFound(e)) return Result.NOT_REGISTERED;
            throw new TransientFailureException("SML lookup failed for " + participantId + ": " + e.getMessage(), e);
        }
        try {
            return client.getServiceGroupOrNull(pid) != null ? Result.REGISTERED : Result.NOT_REGISTERED;
        } catch (Exception e) {
            if (isNotFound(e)) return Result.NOT_REGISTERED;
            throw new TransientFailureException("SMP lookup failed for " + participantId + ": " + e.getMessage(), e);
        }
    }

    private static boolean isNotFound(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String n = t.getClass().getSimpleName();
            String m = String.valueOf(t.getMessage());
            if (n.contains("DNSResolution") || n.contains("NotFound") || n.contains("UnknownHost")
                    || m.contains("NXDOMAIN") || m.contains("404") || m.contains("No NAPTR")) {
                return true;
            }
        }
        return false;
    }
}