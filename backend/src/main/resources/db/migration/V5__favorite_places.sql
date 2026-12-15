-- 阶段五：收藏地点持久化（按账号隔离，支持跨设备同步）
CREATE TABLE IF NOT EXISTS favorite_place (
    id          VARCHAR(48)  PRIMARY KEY,
    owner_id    BIGINT       NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    name        VARCHAR(200) NOT NULL,
    location    VARCHAR(255) NOT NULL DEFAULT '',
    dest        VARCHAR(128) NOT NULL DEFAULT '',
    note        TEXT         NOT NULL DEFAULT '',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (owner_id, name, location)
);
CREATE INDEX IF NOT EXISTS idx_fav_owner ON favorite_place(owner_id, created_at DESC);
