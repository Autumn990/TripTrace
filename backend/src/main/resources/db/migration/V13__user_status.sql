-- V13: 用户账号状态（支持管理员封禁/解封违规用户）
ALTER TABLE app_user
    ADD COLUMN IF NOT EXISTS status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE';
