package com.waitflow.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.web.embedded.EmbeddedWebServerFactoryCustomizerAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** application.yml의 신뢰 Proxy 설정이 실제 Tomcat에서 어떻게 동작하는지 확인한다. */
class TrustedProxyConfigurationTest {

    private static final String SPOOFED_IP = "203.0.113.9";

    @Test
    void ignoresForwardedHeadersFromUntrustedAddress() throws Exception {
        String observed = observe("--WAITFLOW_TRUSTED_PROXIES=10[.]231[.]77[.]2");

        assertThat(observed).isEqualTo("127.0.0.1 secure=false");
    }

    @Test
    void usesForwardedHeadersFromTrustedAddress() throws Exception {
        String observed = observe("--WAITFLOW_TRUSTED_PROXIES=127[.]0[.]0[.]1");

        assertThat(observed).isEqualTo(SPOOFED_IP + " secure=true");
    }

    @Test
    void trustsOnlyLocalProxyByDefault() throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            String trusted = context.getEnvironment()
                .getProperty("server.tomcat.remoteip.internal-proxies");

            assertThat("127.0.0.1").matches(trusted);
            assertThat("0:0:0:0:0:0:0:1").matches(trusted);
            assertThat("172.22.0.1").doesNotMatch(trusted);
            assertThat("192.168.0.10").doesNotMatch(trusted);
            assertThat(request(context)).isEqualTo(SPOOFED_IP + " secure=true");
        }
    }

    private static String observe(String... arguments) throws Exception {
        try (ConfigurableApplicationContext context = start(arguments)) {
            return request(context);
        }
    }

    private static ConfigurableApplicationContext start(String... arguments) {
        String[] all = new String[arguments.length + 1];
        all[0] = "--server.port=0";
        System.arraycopy(arguments, 0, all, 1, arguments.length);
        return new SpringApplicationBuilder(ProbeApplication.class)
            .web(WebApplicationType.SERVLET)
            .run(all);
    }

    private static String request(ConfigurableApplicationContext context)
        throws IOException, InterruptedException {
        String port = context.getEnvironment().getProperty("local.server.port");
        HttpRequest request = HttpRequest
            .newBuilder(URI.create("http://127.0.0.1:" + port + "/probe"))
            .header("X-Forwarded-For", SPOOFED_IP)
            .header("X-Forwarded-Proto", "https")
            .build();
        return HttpClient.newHttpClient()
            .send(request, HttpResponse.BodyHandlers.ofString())
            .body();
    }

    @SpringBootConfiguration
    @ImportAutoConfiguration({
        EmbeddedWebServerFactoryCustomizerAutoConfiguration.class,
        ServletWebServerFactoryAutoConfiguration.class,
        DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class,
        HttpMessageConvertersAutoConfiguration.class
    })
    static class ProbeApplication {

        @RestController
        static class ProbeController {

            @GetMapping("/probe")
            String probe(HttpServletRequest request) {
                return request.getRemoteAddr() + " secure=" + request.isSecure();
            }
        }
    }
}
