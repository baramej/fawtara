package com.baramej.fawtara.domain;

public final class TransmissionEnums {
    private TransmissionEnums() {}

    public enum Direction { OUTBOUND, INBOUND }
    public enum DocKind   { INVOICE, CREDIT_NOTE, TDD, MLS }
    public enum TxStatus  { PENDING, SENT, FAILED, RECEIVED, MLS_TIMEOUT }    /** TDD DocumentTypeCode (codelist TDD-dtc) */
    public enum TddType   { S, R, D }
}