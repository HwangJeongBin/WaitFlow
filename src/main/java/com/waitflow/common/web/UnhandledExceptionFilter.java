package com.waitflow.common.web;

import com.waitflow.common.error.UnhandledExceptionReporter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 어떤 Handler도 처리하지 않아 500이 되는 예외를 관찰하고 그대로 다시 던진다. requestId를 쓰기 위해
 * {@link HttpRequestTraceFilter} 바로 안쪽에 둔다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class UnhandledExceptionFilter extends OncePerRequestFilter {

    /** 장애 접수 자체의 실패를 다시 장애로 등록하면 되풀이되므로 제외한다. */
    private static final String INTERNAL_PATH = "/api/v1/internal/";

    private final UnhandledExceptionReporter reporter;

    public UnhandledExceptionFilter(UnhandledExceptionReporter reporter) {
        this.reporter = reporter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith(INTERNAL_PATH);
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            filterChain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException | Error exception) {
            reporter.report(
                exception, operation(request), MDC.get(HttpRequestTraceFilter.MDC_KEY)
            );
            throw exception;
        }
    }

    private static String operation(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return request.getMethod() + " " + (pattern == null ? "(경로 미확인)" : pattern);
    }
}
