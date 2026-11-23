package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * All Peppol network settings in one place (prefix fawtara.peppol).
 * Switching TESTBED → PREPROD → PRODUCTION is configuration only.
 */
@Data
@Component
@ConfigurationProperties(prefix = "fawtara.peppol")
public class PeppolProperties {

    public enum Mode { TESTBED, PREPROD, PRODUCTION }

    /** TESTBED / PREPROD use the Peppol test SML + test PKI; PRODUCTION uses production. */
    private Mode mode = Mode.TESTBED;

    // ── Our Access Point ──────────────────────────────────────────
    private String apSeatId = "POM001182";              // AS4 From/PartyId, cert CN
    private String mlsValue = "001182";                 // 6-digit SPID (0242 scheme)
    private String apParticipantId = "0248:POM001182";  // SBDH sender of our TDDs
    private String apEndpointUrl;                       // our public AS4 URL
    private String smpRegistrationUrl;

    // ── Tax reporting (C5 / C6) ───────────────────────────────────
    /** C5 participant the TDD is addressed to (SBDH receiver), scheme:value */
    private String c5Participant = "0242:000006-TESTBED.3001";
    /** TDD ReceivingParty EndpointID (scheme 0242) — default when the client has none */
    private String taxAuthorityId = "000006-TESTBED.3001";
    /** TDD ReportingParty EndpointID (scheme 0248) — Testbed accepted our AP id */
    private String tddReportingParty = "POM001182";

    // ── MLS ───────────────────────────────────────────────────────
    /** If set, MLS is sent to this URL instead of SMP lookup (Testbed controller). */
    private String mlsEndpointOverride;
    private long mlsTimeoutMinutes = 20;

    // ── Testbed helpers ───────────────────────────────────────────
    /** true = invoices go to the fixed Testbed C3 below instead of the buyer */
    private boolean useTestbed = false;
    private String testbedReceiverScheme = "9922";
    private String testbedReceiverValue = "OPTBCNTRLP1007";
    /** Sandbox only — no AS4 at all, MLS AB simulated */
    private boolean mockClearance = false;

    // ── Security ──────────────────────────────────────────────────
    private boolean checkReceiverApCertificate = false;

    public boolean isProductionNetwork() {
        return mode == Mode.PRODUCTION;
    }
}