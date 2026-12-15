-- V14: 支持限时封禁（banned_until 为空表示永久封禁）
ALTER TABLE app_user
    ADD COLUMN IF NOT EXISTS banned_until TIMESTAMPTZ;
