package com.waitflow.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class HttpRequestTraceFilterTest {

    private final HttpRequestTraceFilter filter = new HttpRequestTraceFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void preservesSafeRequestIdInResponseAndMdc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpRequestTraceFilter.REQUEST_ID_HEADER, "booking-123:retry.2");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> requestIdDuringChain = new AtomicReference<>();

        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) ->
            requestIdDuringChain.set(MDC.get(HttpRequestTraceFilter.MDC_KEY))
        );

        assertThat(response.getHeader(HttpRequestTraceFilter.REQUEST_ID_HEADER))
            .isEqualTo("booking-123:retry.2");
        assertThat(requestIdDuringChain).hasValue("booking-123:retry.2");
        assertThat(MDC.get(HttpRequestTraceFilter.MDC_KEY)).isNull();
    }

    @Test
    void replacesUnsafeRequestIdWithServerUuid() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpRequestTraceFilter.REQUEST_ID_HEADER, "unsafe id\nvalue");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) -> { });

        assertThat(response.getHeader(HttpRequestTraceFilter.REQUEST_ID_HEADER))
            .matches("[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }

    @Test
    void restoresPreviousMdcWhenRequestFails() {
        MDC.put(HttpRequestTraceFilter.MDC_KEY, "outer-request");
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(
            request,
            response,
            (ignoredRequest, ignoredResponse) -> {
                throw new ServletException("simulated failure");
            }
        )).isInstanceOf(ServletException.class);
        assertThat(MDC.get(HttpRequestTraceFilter.MDC_KEY)).isEqualTo("outer-request");
    }
}
