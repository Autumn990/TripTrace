-- V12: RBAC 管理员角色 + 动态热门目的地表

ALTER TABLE app_user
    ADD COLUMN IF NOT EXISTS role VARCHAR(32) NOT NULL DEFAULT 'USER';

CREATE TABLE IF NOT EXISTS destinations (
    city_code            VARCHAR(64) PRIMARY KEY,
    name                 VARCHAR(64) NOT NULL,
    region               VARCHAR(32) NOT NULL DEFAULT '国内',
    subtitle             VARCHAR(255) NOT NULL DEFAULT '',
    cover_url            VARCHAR(512) NOT NULL DEFAULT '',
    recommended_days     VARCHAR(64) NOT NULL DEFAULT '3-4天',
    budget_per_person    INT NOT NULL DEFAULT 2000,
    detail_json          TEXT NOT NULL,
    heat_score           INT NOT NULL DEFAULT 0,
    is_pinned            BOOLEAN NOT NULL DEFAULT FALSE,
    is_active            BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_destinations_active_sort
    ON destinations (is_active, is_pinned DESC, heat_score DESC);
