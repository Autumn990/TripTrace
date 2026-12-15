-- 阶段十一：社区帖子评论与复刻计数、行程费用明细记账流水、收藏地点营业/门票/坐标元数据
ALTER TABLE travel_post
    ADD COLUMN IF NOT EXISTS clone_count INTEGER NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS travel_post_comment (
    id          VARCHAR(48) PRIMARY KEY,
    post_id     VARCHAR(48) NOT NULL REFERENCES travel_post(id) ON DELETE CASCADE,
    author_id   BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    content     TEXT        NOT NULL,
    likes_count INTEGER     NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_post_comment_post ON travel_post_comment(post_id, created_at DESC);

CREATE TABLE IF NOT EXISTS travel_post_comment_like (
    comment_id VARCHAR(48) NOT NULL REFERENCES travel_post_comment(id) ON DELETE CASCADE,
    user_id    BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (comment_id, user_id)
);

CREATE TABLE IF NOT EXISTS travel_post_favorite (
    post_id    VARCHAR(48) NOT NULL REFERENCES travel_post(id) ON DELETE CASCADE,
    user_id    BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (post_id, user_id)
);

ALTER TABLE trip
    ADD COLUMN IF NOT EXISTS expenses_initialized BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS trip_expense (
    id           VARCHAR(48)      PRIMARY KEY,
    trip_id      VARCHAR(32)      NOT NULL REFERENCES trip(id) ON DELETE CASCADE,
    owner_id     BIGINT           NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    day_index    INTEGER          NOT NULL DEFAULT 1,
    expense_date VARCHAR(16)      NOT NULL DEFAULT '',
    category     VARCHAR(32)      NOT NULL DEFAULT '餐饮美食',
    title        VARCHAR(160)     NOT NULL,
    amount       DOUBLE PRECISION NOT NULL DEFAULT 0,
    note         TEXT             NOT NULL DEFAULT '',
    created_at   TIMESTAMPTZ      NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ      NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_trip_expense_trip ON trip_expense(trip_id, day_index, created_at);

ALTER TABLE favorite_place
    ADD COLUMN IF NOT EXISTS opening_hours VARCHAR(128) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS ticket_info   VARCHAR(200) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS lng           DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS lat           DOUBLE PRECISION;

-- 为已预置的热门收藏景点补全参考开放时间、门票与坐标（仅补充空字段）
UPDATE favorite_place SET opening_hours = '07:00 - 18:00（建议游玩 2-3 小时）', ticket_info = '¥45（飞来峰景区门票，寺庙香花券另购 ¥30）', lng = 120.1014, lat = 30.2408
WHERE name LIKE '%灵隐寺%' AND opening_hours = '';

UPDATE favorite_place SET opening_hours = '全天开放（游船 08:00 - 17:30）', ticket_info = '环湖公园免费开放，登三潭印月游船 ¥70', lng = 120.1489, lat = 30.2465
WHERE name LIKE '%西湖%' AND opening_hours = '';

UPDATE favorite_place SET opening_hours = '08:30 - 17:00（周一闭馆）', ticket_info = '旺季 ¥60 / 淡季 ¥40（需提前 7 天实名预约）', lng = 116.3970, lat = 39.9180
WHERE name LIKE '%故宫%' AND opening_hours = '';

UPDATE favorite_place SET opening_hours = '07:30 - 18:00（建议上午早入园）', ticket_info = '成人票 ¥55（园内观光车 ¥30）', lng = 104.1456, lat = 30.7336
WHERE name LIKE '%熊猫%' AND opening_hours = '';

UPDATE favorite_place SET opening_hours = '08:30 - 18:00', ticket_info = '成人票 ¥120（含一号、二号、三号坑及铜车马馆）', lng = 109.2784, lat = 34.3841
WHERE name LIKE '%兵马俑%' AND opening_hours = '';

UPDATE favorite_place SET opening_hours = '全天开放（码头轮渡 07:10 - 17:50）', ticket_info = '往返过渡船票 ¥35 起（核心景点联票 ¥90）', lng = 118.0672, lat = 24.4443
WHERE name LIKE '%鼓浪屿%' AND opening_hours = '';
