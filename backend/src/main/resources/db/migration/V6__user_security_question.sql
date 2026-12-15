-- 阶段六：用户密保问题（登录后强制设置密保，支持忘记密码密保找回）
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS security_question VARCHAR(255);
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS security_answer_hash VARCHAR(100);
