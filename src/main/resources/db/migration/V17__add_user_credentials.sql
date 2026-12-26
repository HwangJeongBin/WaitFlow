ALTER TABLE users
    ADD COLUMN login_id VARCHAR(30),
    ADD COLUMN password_hash VARCHAR(255),
    ADD CONSTRAINT uk_users_login_id UNIQUE (login_id),
    ADD CONSTRAINT chk_users_login_id_lowercase CHECK (login_id = LOWER(login_id)),
    ADD CONSTRAINT chk_users_credentials_together
        CHECK ((login_id IS NULL) = (password_hash IS NULL));
