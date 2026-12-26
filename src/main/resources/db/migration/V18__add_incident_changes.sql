CREATE TABLE app_deployments (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    git_sha CHAR(40),
    started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON COLUMN app_deployments.git_sha IS 'NULL이면 버전을 알 수 없는 배포';

ALTER TABLE incidents
    ADD COLUMN git_sha CHAR(40),
    ADD COLUMN last_git_sha CHAR(40),
    ADD COLUMN deployment_id BIGINT REFERENCES app_deployments (id),
    ADD COLUMN changes TEXT;

COMMENT ON COLUMN incidents.git_sha IS '장애를 처음 기록한 버전';
COMMENT ON COLUMN incidents.last_git_sha IS '마지막으로 재발한 버전';
COMMENT ON COLUMN incidents.deployment_id IS '장애 시작 시각에 실행 중이던 배포';
COMMENT ON COLUMN incidents.changes IS '원인 후보 PR 목록(JSON). diff는 저장하지 않는다';

ALTER TABLE incident_analyses
    ADD COLUMN discarded_changes INTEGER NOT NULL DEFAULT 0;

ALTER TABLE incident_tasks DROP CONSTRAINT ck_incident_task_type;
ALTER TABLE incident_tasks ADD CONSTRAINT ck_incident_task_type CHECK (type IN (
    'NOTIFY_OPENED', 'NOTIFY_REOPENED', 'NOTIFY_RESOLVED',
    'CREATE_ISSUE', 'COMMENT_REOPENED', 'COMMENT_RESOLVED',
    'COLLECT_CHANGES', 'ANALYZE', 'COMMENT_ANALYSIS'
));
