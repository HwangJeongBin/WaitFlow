package com.waitflow.incident.change;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ChangeRedactorTest {

    @ParameterizedTest
    @MethodSource("secrets")
    void findsSecretsWithAKnownFormat(String secret) {
        assertThat(ChangeRedactor.containsSecret("+  value: " + secret)).isTrue();
        assertThat(ChangeRedactor.title("키 교체 " + secret)).isEqualTo("***");
    }

    /** 실제 비밀값처럼 보이는 문자열이 소스에 남지 않도록 실행할 때 만든다. */
    static Stream<String> secrets() {
        return Stream.of(
            "-----BEGIN RSA " + "PRIVATE KEY-----",
            "ghp_" + "a".repeat(36),
            "github_pat_" + "a".repeat(30),
            "sk-ant-" + "a".repeat(20),
            "xoxb-" + "1".repeat(20),
            "https://hooks.slack.com/" + "services/T000/B000/x",
            "AKIA" + "A".repeat(16),
            "AIza" + "a".repeat(35),
            "eyJ" + "a".repeat(10) + ".eyJ" + "a".repeat(10) + ".sig"
        );
    }

    @Test
    void findsASecretSplitByInvisibleCharacters() {
        String secret = "gh\u200Bp_" + "a".repeat(18) + "\u2060" + "a".repeat(18);

        assertThat(ChangeRedactor.containsSecret(secret)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        ".env", "infra/.env.local", "certs/server.pem", "infra/alertmanager/secrets/token",
        "src/main/resources/db-credentials.yml", "App/Client-SECRET.json"
    })
    void recognizesPathsThatMayHoldSecrets(String path) {
        assertThat(ChangeRedactor.isSensitivePath(path)).isTrue();
    }

    @Test
    void leavesOrdinaryPathsAndCodeUnchanged() {
        String code = "+        return reservationRepository.findById(id);";

        assertThat(ChangeRedactor.isSensitivePath("src/main/java/com/waitflow/Slot.java")).isFalse();
        assertThat(ChangeRedactor.containsSecret(code)).isFalse();
        assertThat(ChangeRedactor.mask("Slot.java", code)).isEqualTo(code);
        assertThat(ChangeRedactor.title("예약 확정 순서 변경")).isEqualTo("예약 확정 순서 변경");
    }

    @Test
    void masksNamedValuesWithoutChangingTheNumberOfLines() {
        String masked = ChangeRedactor.mask("application.yml", """
            +spring:
            +  password: hunter2 with spaces
            +  url: jdbc:postgresql://user:hunter2@db/waitflow
            +  timeout: 3s
            """);

        assertThat(masked).doesNotContain("hunter2").contains("password: ***", "timeout: 3s");
        assertThat(masked.lines()).hasSize(4);
    }

    @Test
    void masksValuesInCodeAndMarkup() {
        assertThat(ChangeRedactor.mask("Client.java", """
            +client.password("hunter2");
            +String apiKey = "hunter2";
            +headers.set("Authorization", "Bearer hunter2hunter2");
            """)).doesNotContain("hunter2");
        assertThat(ChangeRedactor.mask("settings.xml", "+<password>hunter2</password>"))
            .isEqualTo("+<password>***</password>");
    }
}
