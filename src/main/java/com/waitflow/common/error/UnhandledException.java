package com.waitflow.common.error;

import java.time.Instant;

/** {@code operation}은 경로 값이 들어가지 않은 요청 Pattern이나 작업 종류다. */
public record UnhandledException(
    Throwable throwable,
    ExceptionSignature signature,
    String operation,
    String requestId,
    Instant occurredAt
) {
}
