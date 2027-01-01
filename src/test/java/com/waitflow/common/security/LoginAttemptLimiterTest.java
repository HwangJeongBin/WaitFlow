package com.waitflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.waitflow.common.metrics.WaitflowMetrics;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@Timeout(30)
class LoginAttemptLimiterTest {

    private static final String ATTACKER = "203.0.113.1";
    private static final String VICTIM = "203.0.113.2";
    private static final Duration WINDOW = Duration.ofMinutes(10);

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    private static HikariDataSource dataSource;
    private static JdbcClient jdbcClient;

    private final LoginAttemptLimiter limiter = limiter(Duration.ZERO);

    @BeforeAll
    static void migrate() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(POSTGRES.getJdbcUrl());
        dataSource.setUsername(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbcClient = JdbcClient.create(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    @BeforeEach
    void clear() {
        jdbcClient.sql("TRUNCATE login_attempts").update();
    }

    @Test
    void blocksAccountFromSameAddressAfterFiveFailures() {
        fail(ATTACKER, "user1", 5);

        assertThat(retryAfter(ATTACKER, "user1")).isBetween(WINDOW.toSeconds() - 5, WINDOW.toSeconds());
        assertThatCode(() -> fail(ATTACKER, "user2", 1)).doesNotThrowAnyException();
    }

    @Test
    void doesNotLockVictimOnAnotherAddress() {
        fail(ATTACKER, "victim", 5);

        assertBlocked(ATTACKER, "victim");
        assertThatCode(() -> succeed(VICTIM, "victim")).doesNotThrowAnyException();
    }

    @Test
    void blocksAddressAfterThirtyFailuresAcrossAccounts() {
        for (int index = 0; index < 30; index++) {
            fail(ATTACKER, "user" + index, 1);
        }

        assertBlocked(ATTACKER, "never-tried");
        assertThatCode(() -> succeed(VICTIM, "never-tried")).doesNotThrowAnyException();
    }

    @Test
    void releasesWhenOldestFailureLeavesWindowEvenIfBlockedAttemptsContinue() {
        fail(ATTACKER, "user1", 1);
        advance(Duration.ofMinutes(4));
        fail(ATTACKER, "user1", 4);
        assertThat(retryAfter(ATTACKER, "user1")).isBetween(355L, 360L);
        advance(Duration.ofSeconds(350));
        assertBlocked(ATTACKER, "user1");

        advance(Duration.ofSeconds(10));

        assertThatCode(() -> fail(ATTACKER, "user1", 1)).doesNotThrowAnyException();
        assertThat(retryAfter(ATTACKER, "user1")).isBetween(235L, 240L);
    }

    @Test
    void successClearsAccountFailuresButKeepsAddressFailures() {
        for (int round = 0; round < 7; round++) {
            fail(ATTACKER, "own-account", 4);
            succeed(ATTACKER, "own-account");
        }
        fail(ATTACKER, "own-account", 2);

        assertBlocked(ATTACKER, "own-account");
        assertBlocked(ATTACKER, "victim");
    }

    @Test
    void doesNotCountSuccessfulLogins() {
        for (int index = 0; index < 100; index++) {
            succeed(ATTACKER, "user" + index);
            succeed(ATTACKER, "user1");
        }

        assertThat(storedAttempts()).isZero();
    }

    @Test
    void countsUserAndAdminSeparately() {
        fail(ATTACKER, "admin", 5);

        assertThatCode(() -> limiter.begin(LoginScope.ADMIN, ATTACKER, "admin").close())
            .doesNotThrowAnyException();
    }

    @Test
    void treatsDifferentSpellingsOfOneLoginIdAsSameAccount() {
        for (String spelling : List.of("User1", "USER1", " user1", "user1 ", "uSER1")) {
            fail(ATTACKER, spelling, 1);
        }

        assertBlocked(ATTACKER, "user1");
    }

    @Test
    void groupsIpv6AddressesBySlash64() {
        for (int index = 1; index <= 5; index++) {
            fail("2001:db8:1:2::" + index, "user1", 1);
        }

        assertBlocked("2001:db8:1:2:ffff::9", "user1");
        assertThatCode(() -> succeed("2001:db8:1:3::1", "user1")).doesNotThrowAnyException();
    }

    @Test
    void releasesPlaceWithoutCountingWhenPasswordWasNotChecked() {
        for (int index = 0; index < 50; index++) {
            limiter.begin(LoginScope.USER, ATTACKER, "user1").close();
        }

        assertThat(storedAttempts()).isZero();
    }

    @Test
    void removesExpiredAttemptsLittleByLittle() {
        for (int index = 0; index < 250; index++) {
            fail("198.51.100." + index, "user1", 1);
        }
        advance(WINDOW);

        succeed(VICTIM, "user1");
        assertThat(storedAttempts()).isEqualTo(150);
        succeed(VICTIM, "user1");
        succeed(VICTIM, "user1");

        assertThat(storedAttempts()).isZero();
    }

    @Test
    void doesNotStoreLoginIdAsTyped() {
        fail(ATTACKER, "typed-password-by-mistake", 1);

        assertThat(jdbcClient.sql("SELECT account_key FROM login_attempts")
            .query(String.class).single()).matches("[0-9a-f]{64}");
    }

    @Test
    void sharesLimitBetweenServers() throws Exception {
        LoginAttemptLimiter first = limiter(Duration.ofSeconds(10));
        LoginAttemptLimiter second = limiter(Duration.ofSeconds(10));

        assertThat(countCheckedWhenSentTogether(
            index -> index % 2 == 0 ? first : second, 200, index -> "user1"
        )).isEqualTo(5);
        assertThat(countCheckedWhenSentTogether(
            index -> index % 2 == 0 ? first : second, 200, index -> "user" + index
        )).isEqualTo(25);
    }

    @Test
    void successOnOneServerClearsAccountFailuresOnAnother() {
        fail(ATTACKER, "user1", 4);

        limiter(Duration.ZERO).begin(LoginScope.USER, ATTACKER, "user1").succeeded();

        assertThatCode(() -> fail(ATTACKER, "user1", 4)).doesNotThrowAnyException();
    }

    @Test
    void releasesPlacesOfStoppedServer() {
        for (int index = 0; index < 5; index++) {
            limiter.begin(LoginScope.USER, ATTACKER, "user1");
        }
        assertThatThrownBy(() -> succeed(ATTACKER, "user1"))
            .isInstanceOf(TooManyLoginAttemptsException.class);

        advance(LoginAttemptLimiter.PENDING_TIMEOUT);

        assertThatCode(() -> succeed(ATTACKER, "user1")).doesNotThrowAnyException();
    }

    @Test
    void concurrentWrongPasswordsNeverExceedAccountLimit() throws Exception {
        LoginAttemptLimiter waiting = limiter(Duration.ofSeconds(10));

        assertThat(countCheckedWhenSentTogether(server -> waiting, 200, index -> "user1")).isEqualTo(5);
    }

    @Test
    void concurrentWrongPasswordsNeverExceedAddressLimit() throws Exception {
        LoginAttemptLimiter waiting = limiter(Duration.ofSeconds(10));

        assertThat(countCheckedWhenSentTogether(server -> waiting, 200, index -> "user" + index))
            .isEqualTo(30);
    }

    @Test
    void concurrentCorrectPasswordsWaitForPlaceInsteadOfBeingRejected() throws Exception {
        LoginAttemptLimiter waiting = limiter(Duration.ofSeconds(10));

        List<Future<Boolean>> results = sendTogether(50, index -> {
            try (LoginAttemptLimiter.Attempt attempt =
                     waiting.begin(LoginScope.ADMIN, ATTACKER, "admin")) {
                Thread.sleep(5);
                attempt.succeeded();
                return true;
            }
        });

        for (Future<Boolean> result : results) {
            assertThat(result.get()).isTrue();
        }
        assertThat(storedAttempts()).isZero();
    }

    @Test
    void rejectsAfterWaitingWhenPlacesStayTaken() {
        LoginAttemptLimiter waiting = limiter(Duration.ofMillis(50));
        for (int index = 0; index < 5; index++) {
            waiting.begin(LoginScope.USER, ATTACKER, "user1");
        }

        assertThatThrownBy(() -> waiting.begin(LoginScope.USER, ATTACKER, "user1"))
            .isInstanceOf(TooManyLoginAttemptsException.class);
    }

    @Test
    void doesNotCountServiceErrorsAsWrongPasswords() {
        AuthenticationManager delegate = mock(AuthenticationManager.class);
        when(delegate.authenticate(any()))
            .thenThrow(new InternalAuthenticationServiceException("database unavailable"));
        AuthenticationManager manager = manager(delegate);

        for (int index = 0; index < 10; index++) {
            assertThatThrownBy(() -> manager.authenticate(token()))
                .isInstanceOf(InternalAuthenticationServiceException.class);
        }
        assertThat(storedAttempts()).isZero();
    }

    @Test
    void doesNotCheckPasswordWhileBlocked() {
        AtomicInteger checked = new AtomicInteger();
        AuthenticationManager manager = manager(authentication -> {
            checked.incrementAndGet();
            throw new BadCredentialsException("wrong");
        });

        for (int index = 0; index < 5; index++) {
            assertThatThrownBy(() -> manager.authenticate(token()))
                .isInstanceOf(BadCredentialsException.class);
        }
        for (int index = 0; index < 20; index++) {
            assertThatThrownBy(() -> manager.authenticate(token()))
                .isInstanceOf(TooManyLoginAttemptsException.class);
        }

        assertThat(checked).hasValue(5);
    }

    private AuthenticationManager manager(AuthenticationManager delegate) {
        return new RateLimitedAuthenticationManager(
            delegate,
            limiter,
            LoginScope.USER,
            mock(WaitflowMetrics.class)
        );
    }

    private static UsernamePasswordAuthenticationToken token() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(ATTACKER);
        UsernamePasswordAuthenticationToken token =
            UsernamePasswordAuthenticationToken.unauthenticated("user1", "wrong");
        token.setDetails(new WebAuthenticationDetails(request));
        return token;
    }

    private int countCheckedWhenSentTogether(
        IntFunction<LoginAttemptLimiter> target,
        int requests,
        IntFunction<String> loginId
    ) throws Exception {
        AtomicInteger checked = new AtomicInteger();
        List<Future<Boolean>> results = sendTogether(requests, index -> {
            try (LoginAttemptLimiter.Attempt attempt =
                     target.apply(index).begin(LoginScope.USER, ATTACKER, loginId.apply(index))) {
                checked.incrementAndGet();
                Thread.sleep(5);
                attempt.failed();
                return true;
            } catch (TooManyLoginAttemptsException exception) {
                return false;
            }
        });
        for (Future<Boolean> result : results) {
            result.get();
        }
        return checked.get();
    }

    private static List<Future<Boolean>> sendTogether(int requests, IndexedCall call)
        throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < requests; index++) {
                int current = index;
                results.add(executor.submit(() -> {
                    start.await();
                    return call.run(current);
                }));
            }
            start.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        return results;
    }

    private static LoginAttemptLimiter limiter(Duration maxWait) {
        return new LoginAttemptLimiter(
            new LoginLimitProperties(5, 30, WINDOW, maxWait),
            jdbcClient,
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static int storedAttempts() {
        return jdbcClient.sql("SELECT count(*) FROM login_attempts").query(Integer.class).single();
    }

    private void fail(String address, String loginId, int times) {
        for (int index = 0; index < times; index++) {
            limiter.begin(LoginScope.USER, address, loginId).failed();
        }
    }

    private void succeed(String address, String loginId) {
        limiter.begin(LoginScope.USER, address, loginId).succeeded();
    }

    private void assertBlocked(String address, String loginId) {
        assertThat(retryAfter(address, loginId)).isPositive();
    }

    private long retryAfter(String address, String loginId) {
        TooManyLoginAttemptsException exception = catchThrowableOfType(
            TooManyLoginAttemptsException.class,
            () -> limiter.begin(LoginScope.USER, address, loginId)
        );
        assertThat(exception).as("blocked").isNotNull();
        return exception.getRetryAfterSeconds();
    }

    /** Database 시각은 바꿀 수 없으므로 기록된 시각을 과거로 옮긴다. */
    private static void advance(Duration duration) {
        jdbcClient.sql("""
                UPDATE login_attempts
                SET attempted_at = attempted_at - :millis * INTERVAL '1 millisecond',
                    failed_at = failed_at - :millis * INTERVAL '1 millisecond'
                """)
            .param("millis", duration.toMillis())
            .update();
    }

    @FunctionalInterface
    private interface IndexedCall {

        boolean run(int index) throws Exception;
    }
}
