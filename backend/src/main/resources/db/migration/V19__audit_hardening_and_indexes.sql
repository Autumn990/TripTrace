-- V19: 全栈深度审计整改（清单原子初始化标记、草稿来源帖列宽对齐、高频查询索引）

ALTER TABLE trip ADD COLUMN IF NOT EXISTS checklist_initialized BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE trip SET checklist_initialized = TRUE
WHERE EXISTS (SELECT 1 FROM trip_checklist_item i WHERE i.trip_id = trip.id);

ALTER TABLE workspace_draft ALTER COLUMN source_post_id TYPE VARCHAR(48);

CREATE INDEX IF NOT EXISTS idx_trip_member_user_trip ON trip_member (user_id, trip_id);
CREATE INDEX IF NOT EXISTS idx_post_like_user ON travel_post_like (user_id, post_id);
CREATE INDEX IF NOT EXISTS idx_post_fav_user ON travel_post_favorite (user_id, post_id);
CREATE INDEX IF NOT EXISTS idx_comment_like_user ON travel_post_comment_like (user_id, comment_id);
CREATE INDEX IF NOT EXISTS idx_trip_expense_owner ON trip_expense (owner_id, trip_id);
CREATE INDEX IF NOT EXISTS idx_vector_store_source ON vector_store ((metadata->>'source'));
