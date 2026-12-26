package com.waitflow.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.CannotCreateTransactionException;

class ExceptionSignatureTest {

    @Test
    void ignoresTheMessageAndLineNumber() {
        assertThat(fingerprint(failure("user 1", frame("reserve", 10))))
            .isEqualTo(fingerprint(failure("user 2", frame("reserve", 99))));
    }

    @Test
    void separatesDifferentLocationsAndTypes() {
        Throwable other = new IllegalArgumentException();
        other.setStackTrace(new StackTraceElement[] {frame("reserve", 10)});

        assertThat(fingerprint(failure("", frame("reserve", 10))))
            .isNotEqualTo(fingerprint(failure("", frame("cancel", 10))))
            .isNotEqualTo(fingerprint(other));
    }

    @Test
    void usesTheApplicationFrameBelowLibrariesProxiesAndFilters() {
        ExceptionSignature signature = ExceptionSignature.of(new RuntimeException(failure("",
            new StackTraceElement("java.util.Optional", "orElseThrow", "Optional.java", 1),
            new StackTraceElement("com.waitflow.common.error.Any", "report", "Any.java", 1),
            new StackTraceElement("com.waitflow.slot.SlotService$$SpringCGLIB$$0", "x", "", 1),
            frame("lambda$reserve$3", 42)
        )));

        assertThat(signature.type()).isEqualTo(IllegalStateException.class.getName());
        assertThat(signature.location()).isEqualTo("com.waitflow.slot.SlotService.reserve");
        assertThat(signature.line()).isEqualTo(42);
    }

    @Test
    void groupsConnectionFailuresFromEveryEndpoint() {
        assertThat(fingerprint(connectionFailure("reserve")))
            .isEqualTo(fingerprint(connectionFailure("cancel")));
    }

    private static Throwable connectionFailure(String method) {
        Throwable failure = new CannotCreateTransactionException(
            "", new SQLTransientConnectionException("pool")
        );
        failure.setStackTrace(new StackTraceElement[] {frame(method, 1)});
        return failure;
    }

    private static Throwable failure(String message, StackTraceElement... frames) {
        Throwable failure = new IllegalStateException(message);
        failure.setStackTrace(frames);
        return failure;
    }

    private static StackTraceElement frame(String method, int line) {
        return new StackTraceElement(
            "com.waitflow.slot.SlotService", method, "SlotService.java", line
        );
    }

    private static String fingerprint(Throwable throwable) {
        return ExceptionSignature.of(throwable).fingerprint();
    }
}
