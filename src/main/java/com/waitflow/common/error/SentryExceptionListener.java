package com.waitflow.common.error;

import com.waitflow.common.build.BuildVersion;
import io.sentry.Sentry;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.SentryException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 예외 종류와 stack, release만 Sentry에 보낸다. 요청 전체를 자동 수집하는 Spring 연동 대신 기본 SDK를
 * 써서 본문, Header, Cookie와 사용자 정보가 전송 대상에 들어가지 않게 한다. 장애 알림은 Sentry에
 * 의존하지 않는다.
 */
@Component
public class SentryExceptionListener implements UnhandledExceptionListener {

    private static final Logger log = LoggerFactory.getLogger(SentryExceptionListener.class);
    private static final long SHUTDOWN_TIMEOUT_MILLIS = 2_000;

    private final String dsn;
    private final String environment;
    private final BuildVersion version;
    private volatile boolean enabled;

    public SentryExceptionListener(
        @Value("${waitflow.sentry.dsn:}") String dsn,
        @Value("${waitflow.sentry.environment:local}") String environment,
        BuildVersion version
    ) {
        this.dsn = dsn.trim();
        this.environment = environment;
        this.version = version;
    }

    @PostConstruct
    void start() {
        if (dsn.isEmpty()) {
            return;
        }
        try {
            Sentry.init(this::configure);
            enabled = true;
        } catch (RuntimeException exception) {
            // 잘못된 DSN 때문에 서비스가 시작하지 못하는 일은 없어야 한다. DSN은 로그에 남기지 않는다.
            log.warn("Sentry is disabled: {}", exception.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() {
        if (enabled) {
            enabled = false;
            Sentry.close();
        }
    }

    @Override
    public void onUnhandledException(UnhandledException exception) {
        if (!enabled) {
            return;
        }
        SentryEvent event = new SentryEvent(exception.throwable());
        event.setFingerprints(List.of(exception.signature().fingerprint()));
        event.setTag("operation", exception.operation());
        if (exception.requestId() != null) {
            event.setTag("requestId", exception.requestId());
        }
        Sentry.captureEvent(event);
    }

    private void configure(SentryOptions options) {
        options.setDsn(dsn);
        options.setEnvironment(environment);
        version.gitSha().ifPresent(options::setRelease);
        options.addInAppInclude("com.waitflow");
        options.setSendDefaultPii(false);
        options.setAttachServerName(false);
        options.setAttachThreads(false);
        options.setSendModules(false);
        options.setMaxBreadcrumbs(0);
        options.setEnableAutoSessionTracking(false);
        options.setEnableUncaughtExceptionHandler(false);
        options.setShutdownTimeoutMillis(SHUTDOWN_TIMEOUT_MILLIS);
        options.setBeforeSend((event, hint) -> removeSensitiveData(event));
    }

    /** 예외 메시지에는 입력값이나 SQL 값이 들어갈 수 있어 종류와 stack만 남긴다. */
    private static SentryEvent removeSensitiveData(SentryEvent event) {
        event.setRequest(null);
        event.setUser(null);
        event.setMessage(null);
        event.setExtras(null);
        event.setBreadcrumbs(null);
        event.setServerName(null);
        List<SentryException> exceptions = event.getExceptions();
        if (exceptions != null) {
            exceptions.forEach(exception -> exception.setValue(null));
        }
        return event;
    }
}
