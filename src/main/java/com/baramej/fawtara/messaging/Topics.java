package com.baramej.fawtara.messaging;

/** Kafka topic names — one place, no string literals elsewhere. */
public final class Topics {
    private Topics() {}

    public static final String INVOICE_SUBMITTED = "invoices.submitted";
    public static final String INVOICE_PROCESSED = "invoices.processed";
    public static final String INVOICE_TRANSMIT  = "invoices.transmit.invoice";
    public static final String TDD_TRANSMIT      = "invoices.transmit.tdd";
    public static final String INBOUND_RECEIVED = "inbound.received";
    public static final String INBOUND_TDD      = "inbound.tdd";
    /** TDD topic payload: "uuid" (Submit) or "uuid|R" / "uuid|D". */
    public static String tddPayload(String invoiceUuid, String tddType) {
        return (tddType == null || "S".equals(tddType)) ? invoiceUuid : invoiceUuid + "|" + tddType;
    }
}