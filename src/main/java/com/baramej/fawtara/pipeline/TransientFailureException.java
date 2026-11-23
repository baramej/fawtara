package com.baramej.fawtara.pipeline;

/** Temporary failure — network, remote AP down, MinIO/DB hiccup. Retried via retry topics. */
public class TransientFailureException extends RuntimeException {
    public TransientFailureException(String message) { super(message); }
    public TransientFailureException(String message, Throwable cause) { super(message, cause); }
}