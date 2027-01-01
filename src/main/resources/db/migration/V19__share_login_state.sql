-- Backend를 여러 대로 실행해도 어느 서버에서나 같은 로그인 상태와 로그인 시도 횟수를 보게 한다.
-- Session 테이블은 spring-session-jdbc 3.5.7의 schema-postgresql.sql과 같다.
CREATE TABLE spring_session (
    primary_id CHAR(36) NOT NULL,
    session_id CHAR(36) NOT NULL,
    creation_time BIGINT NOT NULL,
    last_access_time BIGINT NOT NULL,
    max_inactive_interval INT NOT NULL,
    expiry_time BIGINT NOT NULL,
    principal_name VARCHAR(100),
    CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);

CREATE UNIQUE INDEX spring_session_ix1 ON spring_session (session_id);
CREATE INDEX spring_session_ix2 ON spring_session (expiry_time);
CREATE INDEX spring_session_ix3 ON spring_session (principal_name);

CREATE TABLE spring_session_attributes (
    session_primary_id CHAR(36) NOT NULL,
    attribute_name VARCHAR(200) NOT NULL,
    attribute_bytes BYTEA NOT NULL,
    CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id)
        REFERENCES spring_session (primary_id) ON DELETE CASCADE
);

CREATE TABLE login_attempts (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    scope VARCHAR(10) NOT NULL,
    address VARCHAR(100) NOT NULL,
    account_key CHAR(64),
    attempted_at TIMESTAMPTZ NOT NULL,
    failed_at TIMESTAMPTZ
);

CREATE INDEX idx_login_attempts_address ON login_attempts (scope, address);
CREATE INDEX idx_login_attempts_attempted_at ON login_attempts (attempted_at);

COMMENT ON TABLE login_attempts IS '비밀번호 확인 중인 시도와 최근 실패. 성공한 시도는 남기지 않는다';
COMMENT ON COLUMN login_attempts.account_key IS
    '아이디의 SHA-256. NULL이면 그 뒤 로그인에 성공해 IP 횟수에만 남은 실패';
COMMENT ON COLUMN login_attempts.failed_at IS 'NULL이면 비밀번호를 확인하는 중';
