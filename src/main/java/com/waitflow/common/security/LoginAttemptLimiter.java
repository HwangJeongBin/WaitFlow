package com.waitflow.common.security;

import com.waitflow.user.service.LoginIds;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 최근 window 동안의 로그인 실패를 (IP + 아이디)와 IP 기준으로 센다. Backend가 여러 대여도 한도가
 * 늘어나지 않도록 횟수를 PostgreSQL에 둔다.
 *
 * <p>비밀번호를 확인하기 전에 {@link #begin}으로 자리를 잡고 결과가 나오면 정산한다. 실패와 진행 중인
 * 요청을 더한 값이 한도를 넘지 않으므로, 동시에 보낸 요청도 한도보다 많이 비밀번호를 확인할 수 없다.
 * 비밀번호를 확인하는 동안에는 Connection과 잠금을 잡고 있지 않는다.
 */
class LoginAttemptLimiter {

    /** 비밀번호를 확인하다 서버가 죽으면 정산되지 않으므로, 이 시간이 지난 자리는 비었다고 본다. */
    static final Duration PENDING_TIMEOUT = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptLimiter.class);
    private static final int MAX_ADDRESS_LENGTH = 100;
    private static final int IPV6_NETWORK_BYTES = 8;
    private static final int EXPIRED_ROWS_PER_ATTEMPT = 100;
    private static final int POLL_MIN_MILLIS = 25;
    private static final int POLL_MAX_MILLIS = 75;

    private final LoginLimitProperties properties;
    private final JdbcClient jdbcClient;
    private final TransactionTemplate transaction;
    /**
     * 한 IP가 동시에 많이 보낸 요청이 DB 잠금을 기다리며 Connection Pool을 차지하지 못하게, 같은 IP의
     * 요청은 서버 안에서 먼저 줄을 세운다. 정확성은 DB 잠금이 지킨다.
     */
    private final ReentrantLock[] gates = Stream.generate(() -> new ReentrantLock(true))
        .limit(64)
        .toArray(ReentrantLock[]::new);

    LoginAttemptLimiter(
        LoginLimitProperties properties,
        JdbcClient jdbcClient,
        PlatformTransactionManager transactionManager
    ) {
        this.properties = properties;
        this.jdbcClient = jdbcClient;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * @throws TooManyLoginAttemptsException 한도에 닿아 비밀번호를 확인하면 안 될 때
     */
    Attempt begin(LoginScope scope, String remoteAddress, String loginId) {
        String address = normalizeAddress(remoteAddress);
        String accountKey = sha256(LoginIds.normalize(loginId));
        long deadline = System.nanoTime() + properties.maxWait().toNanos();
        while (true) {
            Long id = locked(scope, address, () -> tryBegin(scope, address, accountKey));
            if (id != null) {
                return new Attempt(id, scope, address, accountKey);
            }
            // 진행 중인 요청이 성공하면 자리가 다시 난다. 바로 거절하면 맞는 비밀번호도 막힌다.
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new TooManyLoginAttemptsException(1);
            }
            sleep(remaining);
        }
    }

    /** @return 지금은 자리가 없지만 진행 중인 요청이 끝나면 날 수 있으면 null */
    private Long tryBegin(LoginScope scope, String address, String accountKey) {
        Usage usage = findUsage(scope, address, accountKey);
        double blockedSeconds = Math.max(
            usage.accountBlockedSeconds(), usage.addressBlockedSeconds()
        );
        if (blockedSeconds > 0) {
            throw new TooManyLoginAttemptsException((long) Math.ceil(blockedSeconds));
        }
        if (usage.accountFailures() + usage.accountPending() >= properties.maxFailuresPerAccount()
            || usage.addressFailures() + usage.addressPending()
                >= properties.maxFailuresPerAddress()) {
            return null;
        }
        deleteExpired();
        return jdbcClient.sql("""
                INSERT INTO login_attempts (scope, address, account_key, attempted_at)
                VALUES (:scope, :address, :accountKey, statement_timestamp())
                RETURNING id
                """)
            .param("scope", scope.name())
            .param("address", address)
            .param("accountKey", accountKey)
            .query(Long.class)
            .single();
    }

    /** 한도번째로 최근인 실패가 window를 벗어날 때까지 막는다. */
    private Usage findUsage(LoginScope scope, String address, String accountKey) {
        return jdbcClient.sql("""
                WITH recent AS (
                    SELECT failed_at, COALESCE(account_key = :accountKey, FALSE) AS same_account
                    FROM login_attempts
                    WHERE scope = :scope
                      AND address = :address
                      AND (
                          failed_at > statement_timestamp() - :windowMillis * INTERVAL '1 millisecond'
                          OR (failed_at IS NULL AND attempted_at
                              > statement_timestamp() - :pendingMillis * INTERVAL '1 millisecond')
                      )
                )
                SELECT
                    COUNT(failed_at) FILTER (WHERE same_account) AS account_failures,
                    COUNT(*) FILTER (WHERE same_account AND failed_at IS NULL) AS account_pending,
                    COUNT(failed_at) AS address_failures,
                    COUNT(*) FILTER (WHERE failed_at IS NULL) AS address_pending,
                    COALESCE(EXTRACT(EPOCH FROM (
                        (ARRAY_AGG(failed_at ORDER BY failed_at DESC)
                            FILTER (WHERE same_account AND failed_at IS NOT NULL))[:accountLimit]
                        + :windowMillis * INTERVAL '1 millisecond' - statement_timestamp()
                    )), 0)::float8 AS account_blocked_seconds,
                    COALESCE(EXTRACT(EPOCH FROM (
                        (ARRAY_AGG(failed_at ORDER BY failed_at DESC)
                            FILTER (WHERE failed_at IS NOT NULL))[:addressLimit]
                        + :windowMillis * INTERVAL '1 millisecond' - statement_timestamp()
                    )), 0)::float8 AS address_blocked_seconds
                FROM recent
                """)
            .param("scope", scope.name())
            .param("address", address)
            .param("accountKey", accountKey)
            .param("windowMillis", properties.window().toMillis())
            .param("pendingMillis", PENDING_TIMEOUT.toMillis())
            .param("accountLimit", properties.maxFailuresPerAccount())
            .param("addressLimit", properties.maxFailuresPerAddress())
            .query(Usage.class)
            .single();
    }

    /** 새 시도를 한 건 넣을 때마다 만료된 행을 더 많이 지우므로 테이블이 계속 커지지 않는다. */
    private void deleteExpired() {
        jdbcClient.sql("""
                DELETE FROM login_attempts
                WHERE id IN (
                    SELECT id
                    FROM login_attempts
                    WHERE attempted_at
                            <= statement_timestamp() - :windowMillis * INTERVAL '1 millisecond'
                      AND attempted_at
                            <= statement_timestamp() - :pendingMillis * INTERVAL '1 millisecond'
                      AND (failed_at IS NULL OR failed_at
                            <= statement_timestamp() - :windowMillis * INTERVAL '1 millisecond')
                    ORDER BY attempted_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                )
                """)
            .param("windowMillis", properties.window().toMillis())
            .param("pendingMillis", PENDING_TIMEOUT.toMillis())
            .param("limit", EXPIRED_ROWS_PER_ATTEMPT)
            .update();
    }

    private void settle(Attempt attempt, Outcome outcome) {
        locked(attempt.scope, attempt.address, () -> {
            if (outcome == Outcome.FAILED) {
                recordFailure(attempt);
            } else {
                jdbcClient.sql("DELETE FROM login_attempts WHERE id = :id")
                    .param("id", attempt.id)
                    .update();
            }
            if (outcome == Outcome.SUCCEEDED) {
                clearAccountFailures(attempt);
            }
            return null;
        });
    }

    private void recordFailure(Attempt attempt) {
        jdbcClient.sql(
                "UPDATE login_attempts SET failed_at = statement_timestamp() WHERE id = :id"
            )
            .param("id", attempt.id)
            .update();
        // 한도에 닿은 순간에만 남겨 공격이 로그를 채우지 못하게 한다. 아이디는 남기지 않는다.
        Usage usage = findUsage(attempt.scope, attempt.address, attempt.accountKey);
        if (usage.accountFailures() == properties.maxFailuresPerAccount()) {
            logLimited(attempt, "address+account");
        }
        if (usage.addressFailures() == properties.maxFailuresPerAddress()) {
            logLimited(attempt, "address");
        }
    }

    /** 성공해도 IP 실패는 남긴다. 지우면 자기 계정으로 로그인해 한도를 초기화할 수 있다. */
    private void clearAccountFailures(Attempt attempt) {
        jdbcClient.sql("""
                UPDATE login_attempts
                SET account_key = NULL
                WHERE scope = :scope
                  AND address = :address
                  AND account_key = :accountKey
                  AND failed_at IS NOT NULL
                """)
            .param("scope", attempt.scope.name())
            .param("address", attempt.address)
            .param("accountKey", attempt.accountKey)
            .update();
    }

    private static void logLimited(Attempt attempt, String basis) {
        log.warn(
            "Login attempts limited: scope={}, basis={}, address={}",
            attempt.scope,
            basis,
            attempt.address
        );
    }

    /** 잠금을 얻은 뒤 별도 문장으로 조회해야 먼저 끝난 요청의 결과가 보인다. */
    private <T> T locked(LoginScope scope, String address, Supplier<T> action) {
        String lockName = "login:" + scope + ':' + address;
        ReentrantLock gate = gates[Math.floorMod(lockName.hashCode(), gates.length)];
        gate.lock();
        try {
            return transaction.execute(status -> {
                jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtextextended(:name, 0))")
                    .param("name", lockName)
                    .query((resultSet, rowNumber) -> true)
                    .single();
                return action.get();
            });
        } finally {
            gate.unlock();
        }
    }

    private static void sleep(long remainingNanos) {
        long pollMillis = ThreadLocalRandom.current().nextLong(POLL_MIN_MILLIS, POLL_MAX_MILLIS);
        try {
            TimeUnit.NANOSECONDS.sleep(
                Math.min(remainingNanos, TimeUnit.MILLISECONDS.toNanos(pollMillis))
            );
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TooManyLoginAttemptsException(1);
        }
    }

    /** IPv6는 한 사용자가 /64 안의 주소를 마음대로 바꿔 쓸 수 있으므로 /64로 묶는다. */
    private static String normalizeAddress(String remoteAddress) {
        if (remoteAddress == null) {
            return "unknown";
        }
        // ':'가 있는 값만 해석하므로 DNS를 조회하지 않는다.
        if (remoteAddress.indexOf(':') >= 0) {
            try {
                InetAddress parsed = InetAddress.getByName(remoteAddress);
                return parsed instanceof Inet6Address
                    ? HexFormat.ofDelimiter(":").formatHex(
                        Arrays.copyOf(parsed.getAddress(), IPV6_NETWORK_BYTES)
                    ) + "::/64"
                    : parsed.getHostAddress();
            } catch (UnknownHostException exception) {
                return truncate(remoteAddress);
            }
        }
        return truncate(remoteAddress);
    }

    private static String truncate(String value) {
        return value.length() <= MAX_ADDRESS_LENGTH
            ? value
            : value.substring(0, MAX_ADDRESS_LENGTH);
    }

    /** 아이디 칸에 비밀번호를 잘못 넣는 경우가 있어 입력한 값을 그대로 저장하지 않는다. */
    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private enum Outcome {
        SUCCEEDED,
        FAILED,
        RELEASED
    }

    record Usage(
        int accountFailures,
        int accountPending,
        int addressFailures,
        int addressPending,
        double accountBlockedSeconds,
        double addressBlockedSeconds
    ) {
    }

    /** 결과를 알리지 않고 닫으면 횟수에 넣지 않고 자리만 돌려준다. */
    final class Attempt implements AutoCloseable {

        private final long id;
        private final LoginScope scope;
        private final String address;
        private final String accountKey;
        private boolean finished;

        private Attempt(long id, LoginScope scope, String address, String accountKey) {
            this.id = id;
            this.scope = scope;
            this.address = address;
            this.accountKey = accountKey;
        }

        void succeeded() {
            finish(Outcome.SUCCEEDED);
        }

        void failed() {
            finish(Outcome.FAILED);
        }

        @Override
        public void close() {
            finish(Outcome.RELEASED);
        }

        private void finish(Outcome outcome) {
            if (!finished) {
                finished = true;
                settle(this, outcome);
            }
        }
    }
}
