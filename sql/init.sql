-- RAG 向量库扩展（Spring AI PgVectorStore 会自动建 vector_store 表，这里提前启用扩展）
CREATE EXTENSION IF NOT EXISTS vector;

-- 表结构参考（由 spring.ai.vectorstore.pgvector.initialize-schema=true 自动创建，无需手动执行）
-- CREATE TABLE IF NOT EXISTS vector_store (
--     id uuid DEFAULT gen_random_uuid() PRIMARY KEY,
--     content text,
--     metadata json,
--     embedding vector(1024)
-- );
-- CREATE INDEX IF NOT EXISTS vector_store_hnsw_idx ON vector_store USING hnsw (embedding vector_cosine_ops);
