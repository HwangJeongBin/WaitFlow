package com.waitflow.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.sun.net.httpserver.HttpServer;
import com.waitflow.common.build.BuildVersion;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 실제 Sentry 대신 로컬 서버로 전송 내용을 확인한다. */
class SentryExceptionListenerTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String SECRET = "password=hunter2 user@example.com";

    private final BlockingQueue<String> envelopes = new LinkedBlockingQueue<>();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            InputStream body = exchange.getRequestBody();
            if ("gzip".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
                body = new GZIPInputStream(body);
            }
            envelopes.add(new String(body.readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void sendsTheStackAndReleaseWithoutMessages() throws Exception {
        SentryExceptionListener listener = listener(
            "http://public@127.0.0.1:" + server.getAddress().getPort() + "/1", SHA
        );
        listener.start();
        try {
            listener.onUnhandledException(exception());

            String envelope = envelopes.poll(10, TimeUnit.SECONDS);
            assertThat(envelope)
                .contains(
                    "\"type\":\"IllegalStateException\",\"module\":\"java.lang\"",
                    "\"type\":\"IOException\",\"module\":\"java.io\""
                )
                .contains("SentryExceptionListenerTest", "\"release\":\"" + SHA + "\"")
                .contains("request-1", "GET /api/v1/slots/{slotId}")
                .doesNotContain("hunter2", "user@example.com");
        } finally {
            listener.stop();
        }
    }

    @Test
    void staysOffWithoutADsn() throws Exception {
        SentryExceptionListener listener = listener(" ", SHA);
        listener.start();

        listener.onUnhandledException(exception());

        assertThat(envelopes.poll(1, TimeUnit.SECONDS)).isNull();
        listener.stop();
    }

    @Test
    void invalidDsnDoesNotStopTheApplication() {
        SentryExceptionListener listener = listener("not-a-dsn", SHA);

        assertThatCode(() -> {
            listener.start();
            listener.onUnhandledException(exception());
            listener.stop();
        }).doesNotThrowAnyException();
    }

    private static SentryExceptionListener listener(String dsn, String sha) {
        return new SentryExceptionListener(dsn, "test", new BuildVersion(sha));
    }

    private static UnhandledException exception() {
        Throwable failure = new IllegalStateException(SECRET, new IOException(SECRET));
        return new UnhandledException(
            failure, ExceptionSignature.of(failure), "GET /api/v1/slots/{slotId}",
            "request-1", Instant.now()
        );
    }
}
