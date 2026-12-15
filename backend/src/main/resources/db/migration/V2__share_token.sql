-- 阶段三：行程分享令牌（免登录只读页）
ALTER TABLE trip ADD COLUMN IF NOT EXISTS share_token VARCHAR(32);
CREATE UNIQUE INDEX IF NOT EXISTS idx_trip_share_token ON trip(share_token) WHERE share_token IS NOT NULL;
