-- 种子数据（spring.sql.init 随 schema.sql 之后幂等执行：唯一约束冲突则跳过，重复启动不产生脏数据）
-- 密码为 PBKDF2-HMAC-SHA256 摘要（格式 pbkdf2$迭代次数$盐$摘要）：admin123 / staff123
INSERT INTO app_user (username, password_hash)
VALUES ('admin', 'pbkdf2$210000$k4qXz92OxljgfDqd9oDvhg==$jM4Skfi2GLyTL7++zGFTy3/XsHePsouva0OYMMC2gWg=')
ON CONFLICT (username) DO NOTHING;

INSERT INTO app_user (username, password_hash)
VALUES ('staff01', 'pbkdf2$210000$Jg+arMOCHtnspKocYYQx4A==$BopiPxTxn5CARrI5UcOKMAsNtXMH6SgCdl9mrfpGF6U=')
ON CONFLICT (username) DO NOTHING;

-- 调用方隔离：管理后台与飞书机器人也是统一的调用方记录，只是认证方式由平台提供。
INSERT INTO api_client (client_id, name, secret_hash, enabled, auth_type)
VALUES ('console', '管理后台', NULL, 1, 'account-session')
ON CONFLICT (client_id) DO UPDATE SET name = EXCLUDED.name, auth_type = EXCLUDED.auth_type;
INSERT INTO api_client (client_id, name, secret_hash, enabled, auth_type)
VALUES ('feishu', '飞书机器人', NULL, 1, 'feishu-event')
ON CONFLICT (client_id) DO UPDATE SET name = EXCLUDED.name, auth_type = EXCLUDED.auth_type;

-- 入站身份联邦：平台账号是正式的身份提供方（provider=platform），身份标识即用户名；创建平台账号时同步生成。
INSERT INTO user_identity (provider, external_user_id, user_id)
SELECT 'platform', username, id FROM app_user
ON CONFLICT (provider, external_user_id) DO NOTHING;

-- 模型配置种子：仅当一条配置都没有时补一条未启用的默认配置（密钥为空，由管理员在「模型配置」填写后启用）。
INSERT INTO ai_model_config (name, base_url, api_key, model, priority, enabled)
SELECT '默认对话模型', 'https://api.deepseek.com', '', 'deepseek-flash', 100, 0
WHERE NOT EXISTS (SELECT 1 FROM ai_model_config);
