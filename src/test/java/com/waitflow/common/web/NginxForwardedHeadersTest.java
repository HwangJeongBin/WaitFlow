package com.waitflow.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/** 실제 frontend/nginx.conf가 Backend로 넘기는 X-Forwarded-* 값을 확인한다. */
@Testcontainers
class NginxForwardedHeadersTest {

    private static final String NGINX_IMAGE = "nginx:1.30.6-alpine";
    private static final String CONFIG_PATH = "/etc/nginx/conf.d/default.conf";
    private static final String ECHO_CONFIG = """
        server {
            listen 8080;
            location / {
                default_type text/plain;
                return 200 "$http_x_forwarded_for|$http_x_real_ip|$http_x_forwarded_proto";
            }
        }
        """;

    private static final Network NETWORK = Network.newNetwork();

    @Container
    static final GenericContainer<?> BACKEND = new GenericContainer<>(NGINX_IMAGE)
        .withNetwork(NETWORK)
        .withNetworkAliases("backend-1")
        .withCopyToContainer(Transferable.of(ECHO_CONFIG), CONFIG_PATH)
        .withExposedPorts(8080);

    @Container
    static final GenericContainer<?> FRONTEND = new GenericContainer<>(NGINX_IMAGE)
        .dependsOn(BACKEND)
        .withNetwork(NETWORK)
        .withCopyFileToContainer(MountableFile.forHostPath("frontend/nginx.conf"), CONFIG_PATH)
        .withExposedPorts(80)
        .waitingFor(Wait.forHttp("/health"));

    @Test
    void replacesClientSuppliedForwardedFor() throws Exception {
        String[] forwarded = forwarded("X-Forwarded-For", "203.0.113.9");

        assertThat(forwarded[0]).doesNotContain("203.0.113.9").isEqualTo(forwarded[1]);
    }

    @Test
    void keepsHttpsReportedByFrontProxy() throws Exception {
        assertThat(forwarded("X-Forwarded-Proto", "https")[2]).isEqualTo("https");
    }

    @Test
    void usesOwnSchemeWithoutValidForwardedProto() throws Exception {
        assertThat(forwarded("X-Unrelated", "none")[2]).isEqualTo("http");
        assertThat(forwarded("X-Forwarded-Proto", "invalid")[2]).isEqualTo("http");
    }

    private static String[] forwarded(String header, String value) throws Exception {
        URI uri = URI.create(
            "http://" + FRONTEND.getHost() + ":" + FRONTEND.getMappedPort(80) + "/api/probe"
        );
        HttpRequest request = HttpRequest.newBuilder(uri).header(header, value).build();
        return HttpClient.newHttpClient()
            .send(request, HttpResponse.BodyHandlers.ofString())
            .body()
            .split("\\|");
    }
}
