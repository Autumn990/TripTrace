-- 阶段一：账号 + 持久化业务表
-- 注意：vector_store 由 Spring AI 自动建表并维护，不在 Flyway 管理范围，互不干涉。
-- 采用 TIMESTAMPTZ 存时间；金额用 DOUBLE PRECISION；TripPlan 以 JSONB 存整包（查询用冗余列）。

CREATE TABLE IF NOT EXISTS app_user (
    id          BIGSERIAL PRIMARY KEY,
    username    VARCHAR(64)  NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role        VARCHAR(16)  NOT NULL DEFAULT 'USER',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS trip (
    id           VARCHAR(32)  PRIMARY KEY,
    owner_id     BIGINT       NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    destination  VARCHAR(128) NOT NULL,
    days         INTEGER      NOT NULL,
    title        VARCHAR(255),
    plan_json    JSONB        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_trip_owner ON trip(owner_id, created_at DESC);

CREATE TABLE IF NOT EXISTS conversation (
    id           VARCHAR(64)  PRIMARY KEY,
    owner_id     BIGINT       NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    title        VARCHAR(255),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_conversation_owner ON conversation(owner_id, updated_at DESC);

-- 对话全量消息落库；内存滑动窗口仍保留用于模型上下文（窗口外消息不丢，只是不喂给模型）
CREATE TABLE IF NOT EXISTS chat_message (
    id              BIGSERIAL PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL REFERENCES conversation(id) ON DELETE CASCADE,
    role            VARCHAR(16)  NOT NULL,
    content         TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_message_conversation ON chat_message(conversation_id, id);
