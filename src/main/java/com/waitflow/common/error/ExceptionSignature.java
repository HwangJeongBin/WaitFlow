package com.waitflow.common.error;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

/**
 * 같은 원인의 예외를 하나로 묶는 기준. 예외 메시지에는 사용자 정보나 매번 달라지는 값이 섞일 수 있어
 * 쓰지 않고, 줄 번호는 배포마다 바뀌므로 지문에서 뺀다.
 */
public record ExceptionSignature(String type, String location, int line, boolean databaseConnection) {

    private static final String APPLICATION_PACKAGE = "com.waitflow.";
    private static final int MAX_CAUSES = 20;
    private static final int FINGERPRINT_LENGTH = 40;

    public static ExceptionSignature of(Throwable throwable) {
        List<Throwable> causes = causes(throwable);
        Throwable root = causes.getLast();
        String type = root.getClass().getName();
        // 연결을 얻지 못하면 모든 API가 함께 실패하므로 호출 위치로 나누지 않는다.
        if (causes.stream().anyMatch(ExceptionSignature::isConnectionFailure)) {
            return new ExceptionSignature(type, "", 0, true);
        }
        StackTraceElement frame = applicationFrame(causes);
        if (frame == null && root.getStackTrace().length > 0) {
            frame = root.getStackTrace()[0];
        }
        return frame == null
            ? new ExceptionSignature(type, "", 0, false)
            : new ExceptionSignature(
                type,
                frame.getClassName() + "." + methodName(frame),
                Math.max(frame.getLineNumber(), 0),
                false
            );
    }

    public String fingerprint() {
        String source = databaseConnection ? "database-connection" : type + "|" + location;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, FINGERPRINT_LENGTH);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public String simpleType() {
        return type.substring(type.lastIndexOf('.') + 1);
    }

    static List<Throwable> causes(Throwable throwable) {
        List<Throwable> causes = new ArrayList<>();
        Throwable current = throwable;
        while (current != null && causes.size() < MAX_CAUSES && !causes.contains(current)) {
            causes.add(current);
            current = current.getCause();
        }
        return causes;
    }

    private static boolean isConnectionFailure(Throwable throwable) {
        return throwable instanceof SQLTransientConnectionException
            || throwable instanceof CannotGetJdbcConnectionException;
    }

    /** 가장 안쪽 예외부터 WaitFlow 코드의 위치를 찾는다. */
    private static StackTraceElement applicationFrame(List<Throwable> causes) {
        for (Throwable cause : causes.reversed()) {
            for (StackTraceElement frame : cause.getStackTrace()) {
                String name = frame.getClassName();
                if (
                    name.startsWith(APPLICATION_PACKAGE)
                        && !name.contains("$$")
                        && !name.startsWith(APPLICATION_PACKAGE + "common.web.")
                        && !name.startsWith(APPLICATION_PACKAGE + "common.error.")
                ) {
                    return frame;
                }
            }
        }
        return null;
    }

    /** {@code lambda$reserve$3}의 번호는 무관한 수정에도 바뀌므로 바깥 메서드 이름만 쓴다. */
    private static String methodName(StackTraceElement frame) {
        String name = frame.getMethodName();
        String[] parts = name.split("\\$");
        return name.startsWith("lambda$") && parts.length > 1 ? parts[1] : name;
    }
}
