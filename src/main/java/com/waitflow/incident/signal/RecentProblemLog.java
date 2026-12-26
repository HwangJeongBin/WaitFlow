package com.waitflow.incident.signal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.core.AppenderBase;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 최근 WARN 이상 로그의 발생 위치, 예외 종류와 WaitFlow 코드의 호출 위치만 기억한다. 로그 본문에는 사용자 정보가 섞일 수 있어
 * 저장하지 않는다.
 */
@Component
@ConditionalOnIncidentEnabled
public class RecentProblemLog {

    private static final int CAPACITY = 50;
    private static final int MAX_CAUSES = 5;
    private static final int MAX_FRAMES = 5;

    private final Deque<Entry> entries = new ArrayDeque<>();
    private final AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            if (event.getLevel().isGreaterOrEqual(Level.WARN)) {
                add(event);
            }
        }
    };

    @PostConstruct
    void attach() {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            appender.setContext(context);
            appender.setName("incident-recent-problems");
            appender.start();
            context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
        }
    }

    @PreDestroy
    void detach() {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            context.getLogger(Logger.ROOT_LOGGER_NAME).detachAppender(appender);
        }
        appender.stop();
    }

    public List<Entry> entries() {
        synchronized (entries) {
            return List.copyOf(entries);
        }
    }

    private void add(ILoggingEvent event) {
        List<String> exceptions = new ArrayList<>();
        List<IThrowableProxy> causes = new ArrayList<>();
        IThrowableProxy throwable = event.getThrowableProxy();
        while (throwable != null && exceptions.size() < MAX_CAUSES) {
            exceptions.add(throwable.getClassName());
            causes.add(throwable);
            throwable = throwable.getCause();
        }
        Entry entry = new Entry(
            Instant.ofEpochMilli(event.getTimeStamp()),
            event.getLevel().toString(),
            event.getLoggerName(),
            exceptions,
            frames(causes)
        );
        synchronized (entries) {
            if (entries.size() == CAPACITY) {
                entries.removeFirst();
            }
            entries.addLast(entry);
        }
    }

    /** 근본 원인에 가까운 예외부터 {@code 클래스.메서드:줄} 형태로 모은다. */
    private static List<String> frames(List<IThrowableProxy> causes) {
        return causes.reversed().stream()
            .flatMap(cause -> Arrays.stream(cause.getStackTraceElementProxyArray()))
            .map(StackTraceElementProxy::getStackTraceElement)
            .filter(frame -> frame.getClassName().startsWith("com.waitflow.")
                && !frame.getClassName().contains("$$"))
            .map(frame -> frame.getClassName() + "." + frame.getMethodName()
                + ":" + frame.getLineNumber())
            .distinct()
            .limit(MAX_FRAMES)
            .toList();
    }

    public record Entry(
        Instant at, String level, String logger, List<String> exceptions, List<String> frames
    ) {
    }
}
