-- =====================================================================
-- TripTrace（游迹）演示数据清理脚本
-- 配套 sql/demo-data.sql 使用：只删除 demo-* 命名空间与保留 ID 区间内的演示数据。
-- 不执行 DROP TABLE / TRUNCATE / 无 WHERE 的 DELETE；可重复执行（第二次删除 0 行）。
-- 注意：destinations 的 heat_score / is_pinned / is_active 属于对已有行的字段更新，
--       清理脚本不回滚（原始值未知），如需恢复可在管理后台重新置顶或刷新热度。
-- 说明：删除 demo 账号时，数据库外键会级联清理测试期间以 demo 账号新建的行程、
--       会话、帖子、收藏等数据；不影响 admin 与其它真实用户的数据。
-- =====================================================================
BEGIN;

-- 社区互动（先删子表，再删主表）
DELETE FROM travel_post_comment_like
WHERE comment_id IN (SELECT id FROM travel_post_comment WHERE id LIKE 'demo-comment-%');
DELETE FROM travel_post_comment WHERE id LIKE 'demo-comment-%';
DELETE FROM travel_post_like WHERE post_id LIKE 'demo-post-%';
DELETE FROM travel_post_favorite WHERE post_id LIKE 'demo-post-%';
DELETE FROM travel_post WHERE id LIKE 'demo-post-%';

-- 行程账本、修订版本、行程
DELETE FROM trip_expense WHERE id LIKE 'demo-exp-%';
DELETE FROM trip_revision WHERE trip_id LIKE 'demo-trip-%';
DELETE FROM trip WHERE id LIKE 'demo-trip-%';

-- 对话与消息（先删固定区间消息，再删会话；会话删除时级联清理其余消息）
DELETE FROM chat_message WHERE id BETWEEN 910001 AND 910066 AND conversation_id LIKE 'demo-conv-%';
DELETE FROM conversation WHERE id LIKE 'demo-conv-%';

-- 收藏地点与评测结果
DELETE FROM favorite_place WHERE id LIKE 'demo-fav-%';
DELETE FROM eval_result WHERE id BETWEEN 920001 AND 920030;

-- 演示用户（最后删除；其名下残余数据由外键级联清理）
DELETE FROM app_user WHERE id BETWEEN 91001 AND 91010 AND username LIKE 'demo-user-%';

COMMIT;
