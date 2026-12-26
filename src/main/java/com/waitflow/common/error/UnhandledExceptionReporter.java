package com.waitflow.common.error;

import com.waitflow.common.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.util.DisconnectedClientHelper;

/** 처리되지 않은 예외만 골라 등록된 Listener에 알린다. 알림 실패가 원래 예외를 가리지 않게 한다. */
@Component
public class UnhandledExceptionReporter {

    private static final Logger log = LoggerFactory.getLogger(UnhandledExceptionReporter.class);

    private final List<UnhandledExceptionListener> listeners;

    public UnhandledExceptionReporter(List<UnhandledExceptionListener> listeners) {
        this.listeners = List.copyOf(listeners);
    }

    public void report(Throwable throwable, String operation, String requestId) {
        if (listeners.isEmpty() || isExpected(throwable)) {
            return;
        }
        UnhandledException exception = new UnhandledException(
            throwable, ExceptionSignature.of(throwable), operation, requestId, Instant.now()
        );
        for (UnhandledExceptionListener listener : listeners) {
            try {
                listener.onUnhandledException(exception);
            } catch (RuntimeException failure) {
                log.warn("Unhandled exception listener failed: {}",
                    failure.getClass().getSimpleName());
            }
        }
    }

    /** 업무 규칙과 입력 검증 오류, 클라이언트가 끊은 연결은 장애가 아니다. */
    private static boolean isExpected(Throwable throwable) {
        return DisconnectedClientHelper.isClientDisconnectedException(throwable)
            || ExceptionSignature.causes(throwable).stream().anyMatch(cause ->
                cause instanceof BusinessException
                    || cause instanceof ErrorResponse response
                        && response.getStatusCode().is4xxClientError());
    }
}
