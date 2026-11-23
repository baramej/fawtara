package com.baramej.fawtara.pipeline;

/** Deterministic failure — retrying cannot help (bad data, rejected by receiver AP, …). */
public class PermanentFailureException extends RuntimeException {
    public PermanentFailureException(String message) { super(message); }
    public PermanentFailureException(String message, Throwable cause) { super(message, cause); }
}