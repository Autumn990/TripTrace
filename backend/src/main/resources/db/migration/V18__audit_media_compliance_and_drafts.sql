-- V18: 管理员审计日志、社区举报队列、工作台草案持久化、行前待办清单、多人协作与 AA 账单分摊

CREATE TABLE IF NOT EXISTS admin_audit_log (
    id BIGSERIAL PRIMARY KEY,
    admin_username VARCHAR(64) NOT NULL,
    action VARCHAR(64) NOT NULL,
    target_type VARCHAR(32) NOT NULL,
    target_id VARCHAR(128) NOT NULL,
    reason VARCHAR(500),
    detail_json TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_admin_audit_created ON admin_audit_log (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_admin_audit_target ON admin_audit_log (target_type, target_id);

CREATE TABLE IF NOT EXISTS content_report (
    id VARCHAR(36) PRIMARY KEY,
    reporter_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    target_type VARCHAR(16) NOT NULL,
    target_id VARCHAR(64) NOT NULL,
    reason VARCHAR(64) NOT NULL,
    detail VARCHAR(500),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    handled_by VARCHAR(64),
    handle_note VARCHAR(500),
    handled_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_content_report_status ON content_report (status, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uq_content_report_pending
    ON content_report (reporter_id, target_type, target_id)
    WHERE status = 'PENDING';

CREATE TABLE IF NOT EXISTS workspace_draft (
    draft_id VARCHAR(36) PRIMARY KEY,
    owner_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    conversation_id VARCHAR(64),
    source_trip_id VARCHAR(36),
    source_trip_version INT,
    source_post_id VARCHAR(36),
    plan_json TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_workspace_draft_owner ON workspace_draft (owner_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_workspace_draft_conv ON workspace_draft (conversation_id);

CREATE TABLE IF NOT EXISTS trip_checklist_item (
    id VARCHAR(36) PRIMARY KEY,
    trip_id VARCHAR(36) NOT NULL REFERENCES trip(id) ON DELETE CASCADE,
    category VARCHAR(32) NOT NULL DEFAULT '行前准备',
    title VARCHAR(200) NOT NULL,
    checked BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_trip_checklist_trip ON trip_checklist_item (trip_id, sort_order);

CREATE TABLE IF NOT EXISTS trip_member (
    id BIGSERIAL PRIMARY KEY,
    trip_id VARCHAR(36) NOT NULL REFERENCES trip(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    role VARCHAR(16) NOT NULL DEFAULT 'EDITOR',
    joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (trip_id, user_id)
);

ALTER TABLE trip ADD COLUMN IF NOT EXISTS collab_invite_token VARCHAR(64) UNIQUE;

ALTER TABLE trip_expense
    ADD COLUMN IF NOT EXISTS payer_name VARCHAR(64),
    ADD COLUMN IF NOT EXISTS split_members TEXT;
