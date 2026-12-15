-- 阶段七：用户个人资料（头像/昵称/签名/简介）+ 用户旅行帖子与规划分享
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS nickname   VARCHAR(64);
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS avatar_url TEXT;
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS signature  VARCHAR(160);
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS bio        TEXT;
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

CREATE TABLE IF NOT EXISTS travel_post (
    id            VARCHAR(48)  PRIMARY KEY,
    author_id     BIGINT       NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    title         VARCHAR(160) NOT NULL,
    destination   VARCHAR(128) NOT NULL DEFAULT '',
    content       TEXT         NOT NULL,
    trip_id       VARCHAR(32),
    trip_snapshot JSONB,
    visibility    VARCHAR(16)  NOT NULL DEFAULT 'PUBLIC',
    likes_count   INTEGER      NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_travel_post_author ON travel_post(author_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_travel_post_public ON travel_post(visibility, created_at DESC);

CREATE TABLE IF NOT EXISTS travel_post_like (
    post_id    VARCHAR(48) NOT NULL REFERENCES travel_post(id) ON DELETE CASCADE,
    user_id    BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (post_id, user_id)
);
