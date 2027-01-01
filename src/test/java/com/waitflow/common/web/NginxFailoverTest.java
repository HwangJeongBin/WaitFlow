package com.waitflow.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 실제 frontend/nginx.conf가 한쪽 Backend의 실패를 어떻게 넘기는지 확인한다. */
@Testcontainers
class NginxFailoverTest {

    private static final String NGINX_IMAGE = "nginx:1.30.6-alpine";
    private static final String CONFIG_PATH = "/etc/nginx/conf.d/default.conf";
    /** 요청을 받은 뒤 응답 없이 연결을 끊어 처리 도중 죽은 서버를 흉내 낸다. */
    private static final String DROPPING = "server { listen 8080; location / { return 444; } }";
    private static final String HEALTHY =
        "server { listen 8080; location / { default_type text/plain; return 200 \"ok\"; } }";

    private static final Network NETWORK = Network.newNetwork();

    @Container
    static final GenericContainer<?> DROPPING_BACKEND = backend("backend-1", DROPPING);

    @Container
    static final GenericContainer<?> HEALTHY_BACKEND = backend("backend-2", HEALTHY);

    /** 8080에서 아무것도 받지 않아 연결을 거절한다. */
    @Container
    static final GenericContainer<?> REFUSING_BACKEND =
        backend("refusing", "server { listen 9999; }");

    @Test
    void neverSendsDeliveredPostTwice() throws Exception {
        try (GenericContainer<?> proxy = frontend(config())) {
            Set<Integer> statuses = new HashSet<>();
            for (int index = 0; index < 4; index++) {
                statuses.add(send(proxy, "POST", "/api/delivered-post"));
            }

            assertThat(statuses).containsExactlyInAnyOrder(200, 502);
            assertThat(received(DROPPING_BACKEND, "POST /api/delivered-post")
                + received(HEALTHY_BACKEND, "POST /api/delivered-post")).isEqualTo(4);
        }
    }

    @Test
    void retriesGetAndDeleteOnOtherServer() throws Exception {
        for (String method : new String[] {"GET", "DELETE"}) {
            try (GenericContainer<?> proxy = frontend(config())) {
                for (int index = 0; index < 4; index++) {
                    assertThat(send(proxy, method, "/api/repeatable")).isEqualTo(200);
                }
            }
        }
    }

    @Test
    void movesPostWhenServerRefusesConnection() throws Exception {
        String config = config().replace("server backend-1:8080", "server refusing:8080");
        try (GenericContainer<?> proxy = frontend(config)) {
            for (int index = 0; index < 10; index++) {
                assertThat(send(proxy, "POST", "/api/refused-post")).isEqualTo(200);
            }
            assertThat(received(HEALTHY_BACKEND, "POST /api/refused-post")).isEqualTo(10);
        }
    }

    private static String config() throws Exception {
        return Files.readString(Path.of("frontend/nginx.conf"));
    }

    private static GenericContainer<?> backend(String alias, String config) {
        return new GenericContainer<>(NGINX_IMAGE)
            .withNetwork(NETWORK)
            .withNetworkAliases(alias)
            .withCopyToContainer(Transferable.of(config), CONFIG_PATH);
    }

    private static GenericContainer<?> frontend(String config) {
        GenericContainer<?> proxy = new GenericContainer<>(NGINX_IMAGE)
            .withNetwork(NETWORK)
            .withCopyToContainer(Transferable.of(config), CONFIG_PATH)
            .withExposedPorts(80)
            .waitingFor(Wait.forHttp("/health"));
        proxy.start();
        return proxy;
    }

    private static int send(GenericContainer<?> proxy, String method, String path)
        throws Exception {
        URI uri = URI.create("http://" + proxy.getHost() + ":" + proxy.getMappedPort(80) + path);
        return HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(uri)
                .method(method, HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.discarding()
        ).statusCode();
    }

    private static long received(GenericContainer<?> backend, String request) {
        return backend.getLogs().lines().filter(line -> line.contains("\"" + request)).count();
    }
}
