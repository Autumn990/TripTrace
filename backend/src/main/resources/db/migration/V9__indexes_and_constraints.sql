-- 性能优化：修正行程列表排序索引，并补充帖子按作者与可见性筛选索引
CREATE INDEX IF NOT EXISTS idx_trip_owner_updated ON trip(owner_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_travel_post_author_vis ON travel_post(author_id, visibility, created_at DESC);
