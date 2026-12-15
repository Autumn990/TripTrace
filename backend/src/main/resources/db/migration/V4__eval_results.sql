-- 阶段四：双模型评测结果落库（毕设量化数据来源）
CREATE TABLE IF NOT EXISTS eval_result (
    id            BIGSERIAL PRIMARY KEY,
    run_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    model         VARCHAR(16) NOT NULL,
    case_name     VARCHAR(128) NOT NULL,
    latency_ms    BIGINT,
    field_complete DOUBLE PRECISION,
    constraint_ok  BOOLEAN,
    warning_count  INTEGER,
    success       BOOLEAN NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_eval_run ON eval_result(run_at DESC);
