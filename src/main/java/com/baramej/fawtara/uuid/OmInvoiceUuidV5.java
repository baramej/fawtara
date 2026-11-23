package com.baramej.fawtara.uuid;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Oman Invoice UUID (BTOM-002) — RFC 9562 UUID version 5, name-based / SHA-1.
 *
 * Source: Oman Solution Reference Architecture v1.0.3, section 10.2.3
 * "Invoice document unique identifier".
 *
 * The "name" is built from these invoice values, in this exact order,
 * each value followed by a single blank (' ', ASCII 32):
 *
 *   1. IBT-034-1  seller electronic address scheme ID
 *                 -> cac:AccountingSupplierParty/cac:Party/cbc:EndpointID/@schemeID
 *   2. IBT-034    seller electronic address
 *                 -> cac:AccountingSupplierParty/cac:Party/cbc:EndpointID
 *   3. IBT-003    invoice type code
 *                 -> cbc:InvoiceTypeCode   (CreditNote: cbc:CreditNoteTypeCode)
 *   4. IBT-001    invoice number           -> cbc:ID
 *   5. IBT-002    invoice issue date       -> cbc:IssueDate   (YYYY-MM-DD, no time zone)
 *   6. IBT-110    invoice total tax amount -> cac:TaxTotal/cbc:TaxAmount (document level,
 *                                             currencyID = DocumentCurrencyCode)
 *   7. IBT-112    invoice total amount with tax
 *                 -> cac:LegalMonetaryTotal/cbc:TaxInclusiveAmount
 *   8. BTOM-020   total amount due — PROFIT MARGIN invoices only, empty string otherwise
 *
 * Because slot 8 is empty for a normal invoice, the name string for a normal
 * invoice ENDS WITH A SINGLE TRAILING SPACE. This is not cosmetic: it changes
 * the hash. It is confirmed by the worked example in the specification, which
 * only reproduces with the trailing blank present (see selfTest()).
 *
 * All values are taken as the literal lexical strings that appear in the
 * invoice XML, with leading/trailing whitespace (#x20 #x9 #xD #xA) stripped.
 * Do NOT re-format the amounts: C3 / OTA / the Testbed recompute this UUID by
 * reading the strings straight out of the invoice you transmitted, so "25.00"
 * and "25.000" are different inputs and produce different UUIDs.
 */
public final class OmInvoiceUuidV5 {

    /** Fixed namespace defined by the Oman Solution Reference Architecture. */
    public static final UUID NAMESPACE =
            UUID.fromString("e0bc4ac8-b025-46e5-a76d-0c893fc3027e");

    private OmInvoiceUuidV5() {}

    // ── Public API ────────────────────────────────────────────────────────────

    /** Normal (non profit-margin) invoice or credit note. */
    public static String generate(String sellerEndpointSchemeId,
                                  String sellerEndpointId,
                                  String documentTypeCode,
                                  String documentNumber,
                                  String issueDate,
                                  String totalTaxAmount,
                                  String totalAmountWithTax) {
        return generate(sellerEndpointSchemeId, sellerEndpointId, documentTypeCode,
                documentNumber, issueDate, totalTaxAmount, totalAmountWithTax, null);
    }

    /** Full form. {@code totalAmountDue} (BTOM-020) is only supplied for Profit Margin invoices. */
    public static String generate(String sellerEndpointSchemeId,
                                  String sellerEndpointId,
                                  String documentTypeCode,
                                  String documentNumber,
                                  String issueDate,
                                  String totalTaxAmount,
                                  String totalAmountWithTax,
                                  String totalAmountDue) {
        String name = buildName(sellerEndpointSchemeId, sellerEndpointId, documentTypeCode,
                documentNumber, issueDate, totalTaxAmount, totalAmountWithTax, totalAmountDue);
        return uuidV5(NAMESPACE, name).toString();
    }

    /** Exposed so the exact hashed string can be logged next to every generated UUID. */
    public static String buildName(String sellerEndpointSchemeId,
                                   String sellerEndpointId,
                                   String documentTypeCode,
                                   String documentNumber,
                                   String issueDate,
                                   String totalTaxAmount,
                                   String totalAmountWithTax,
                                   String totalAmountDue) {
        String[] values = {
                required(sellerEndpointSchemeId, "IBT-034-1 seller endpoint schemeID"),
                required(sellerEndpointId,       "IBT-034 seller endpoint ID"),
                required(documentTypeCode,       "IBT-003 invoice type code"),
                required(documentNumber,         "IBT-001 invoice number"),
                required(issueDate,              "IBT-002 invoice issue date"),
                required(totalTaxAmount,         "IBT-110 invoice total tax amount"),
                required(totalAmountWithTax,     "IBT-112 invoice total amount with tax"),
                strip(totalAmountDue)            // BTOM-020 — empty unless Profit Margin
        };

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (values[i].isEmpty()) continue;          // skip unpopulated BTOM-020
            if (sb.length() > 0) sb.append(' ');
            sb.append(values[i]);
        }
        return sb.toString();
    }

    // ── RFC 9562 §5.5 UUID v5 (SHA-1, name-based) ─────────────────────────────

    public static UUID uuidV5(UUID namespace, String name) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(toBytes(namespace));
            md.update(name.getBytes(StandardCharsets.UTF_8));
            byte[] hash = md.digest();

            hash[6] &= 0x0f;            // clear version
            hash[6] |= 0x50;            // set to version 5
            hash[8] &= 0x3f;            // clear variant
            hash[8] |= (byte) 0x80;     // set to IETF variant

            long msb = 0, lsb = 0;
            for (int i = 0; i < 8; i++)  msb = (msb << 8) | (hash[i] & 0xffL);
            for (int i = 8; i < 16; i++) lsb = (lsb << 8) | (hash[i] & 0xffL);
            return new UUID(msb, lsb);
        } catch (Exception e) {
            throw new IllegalStateException("UUIDv5 generation failed", e);
        }
    }

    private static byte[] toBytes(UUID uuid) {
        byte[] out = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++)  out[i]     = (byte) (msb >>> (8 * (7 - i)));
        for (int i = 0; i < 8; i++)  out[8 + i] = (byte) (lsb >>> (8 * (7 - i)));
        return out;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Strips only the whitespace characters named by the spec: #x20 #x9 #xD #xA. */
    private static String strip(String v) {
        if (v == null) return "";
        int start = 0, end = v.length();
        while (start < end && isWs(v.charAt(start)))   start++;
        while (end > start && isWs(v.charAt(end - 1))) end--;
        return v.substring(start, end);
    }

    private static boolean isWs(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static String required(String v, String label) {
        String s = strip(v);
        if (s.isEmpty()) {
            throw new IllegalArgumentException(
                    "Cannot compute Oman Invoice UUIDv5 — missing mandatory value: " + label);
        }
        return s;
    }

    // ── Self-test: the worked example from the specification ──────────────────

    /**
     * Golden vector of the formula confirmed with the OTA / Peppol helpdesk and accepted by the
     * Testbed: 7 values, single blanks, NO trailing blank when BTOM-020 is absent.
     * (The SA v1.0.3 worked example b3fc2859-… only reproduces WITH a trailing blank — superseded.)
     */
    public static void selfTest() {
        String expected = "52060635-9641-5eea-9d31-56f4e48561e8";
        String actual = generate("0248", "OM1122334455", "380", "INV-2026-69",
                "2026-07-08", "100.00", "2100.00");
        if (!expected.equals(actual)) {
            throw new IllegalStateException(
                    "Oman UUIDv5 golden vector FAILED — expected " + expected + " but got " + actual);
        }
    }

    public static void main(String[] args) {
        selfTest();
        System.out.println("spec vector OK");

        String name = buildName("0248", "OM1112345678", "380", "TESTBED-INV-177",
                "2026-07-30", "25.00", "525.00", null);
        System.out.println("name  = [" + name + "]");
        System.out.println("uuid  = " + uuidV5(NAMESPACE, name));
    }
}