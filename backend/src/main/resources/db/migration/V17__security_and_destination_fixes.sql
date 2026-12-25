-- V17: JWT 会话版本吊销（改密/封禁/降权立即失效） + 热门目的地主题分类与卡片天数持久化
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS token_version INTEGER NOT NULL DEFAULT 0;

ALTER TABLE destinations ADD COLUMN IF NOT EXISTS tag VARCHAR(32) NOT NULL DEFAULT '热门城市';
ALTER TABLE destinations ADD COLUMN IF NOT EXISTS card_days INTEGER NOT NULL DEFAULT 3;

UPDATE destinations SET tag = '自然风光', card_days = 3 WHERE city_code = 'hangzhou';
UPDATE destinations SET tag = '历史人文', card_days = 4 WHERE city_code = 'beijing';
UPDATE destinations SET tag = '美食休闲', card_days = 4 WHERE city_code = 'chengdu';
UPDATE destinations SET tag = '自然风光', card_days = 3 WHERE city_code = 'dali';
UPDATE destinations SET tag = '历史人文', card_days = 3 WHERE city_code = 'xian';
UPDATE destinations SET tag = '自然风光', card_days = 4 WHERE city_code = 'xiamen';
UPDATE destinations SET tag = '美食休闲', card_days = 4 WHERE city_code = 'osaka';
UPDATE destinations SET tag = '历史人文', card_days = 3 WHERE city_code = 'kyoto';
UPDATE destinations SET tag = '自然风光', card_days = 4 WHERE city_code = 'tokyo';
