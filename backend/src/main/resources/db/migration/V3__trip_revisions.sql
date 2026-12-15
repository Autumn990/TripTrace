-- 阶段三：行程修改版本记录（可回滚）
CREATE TABLE IF NOT EXISTS trip_revision (
    id          BIGSERIAL PRIMARY KEY,
    trip_id     VARCHAR(32) NOT NULL,
    version     INTEGER NOT NULL,
    plan_json   JSONB NOT NULL,
    note        VARCHAR(255),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (trip_id, version)
);
CREATE INDEX IF NOT EXISTS idx_revision_trip ON trip_revision(trip_id, version DESC);
