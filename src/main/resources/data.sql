-- 种子数据（spring.sql.init 随 schema.sql 之后幂等执行：唯一约束冲突则跳过，重复启动不产生脏数据）
-- 密码为 PBKDF2-HMAC-SHA256 摘要（格式 pbkdf2$迭代次数$盐$摘要）：admin123 / staff123
INSERT INTO app_user (username, password_hash, role)
VALUES ('admin', 'pbkdf2$210000$k4qXz92OxljgfDqd9oDvhg==$jM4Skfi2GLyTL7++zGFTy3/XsHePsouva0OYMMC2gWg=', 'ADMIN')
ON CONFLICT (username) DO NOTHING;

INSERT INTO app_user (username, password_hash, role)
VALUES ('staff01', 'pbkdf2$210000$Jg+arMOCHtnspKocYYQx4A==$BopiPxTxn5CARrI5UcOKMAsNtXMH6SgCdl9mrfpGF6U=', 'STAFF')
ON CONFLICT (username) DO NOTHING;

-- 演示用出站映射：admin(uid 1) / staff01(uid 2) 到三个系统的用户号故意与平台 uid 错开，
-- 证明转发用的是映射值而不是"同 id"假设。expense/repair 的 WireMock stub 只接受 1/2，
-- 因此这里做交叉映射（admin→2、staff01→1）；booking 无此限制，用 101/102。
INSERT INTO user_mapping (source_key, user_id, external_user_id)
SELECT 'booking', id, '101' FROM app_user WHERE username = 'admin'
ON CONFLICT DO NOTHING;
INSERT INTO user_mapping (source_key, user_id, external_user_id)
SELECT 'expense', id, '2' FROM app_user WHERE username = 'admin'
ON CONFLICT DO NOTHING;
INSERT INTO user_mapping (source_key, user_id, external_user_id)
SELECT 'repair', id, '2' FROM app_user WHERE username = 'admin'
ON CONFLICT DO NOTHING;
INSERT INTO user_mapping (source_key, user_id, external_user_id)
SELECT 'booking', id, '102' FROM app_user WHERE username = 'staff01'
ON CONFLICT DO NOTHING;
INSERT INTO user_mapping (source_key, user_id, external_user_id)
SELECT 'expense', id, '1' FROM app_user WHERE username = 'staff01'
ON CONFLICT DO NOTHING;
INSERT INTO user_mapping (source_key, user_id, external_user_id)
SELECT 'repair', id, '1' FROM app_user WHERE username = 'staff01'
ON CONFLICT DO NOTHING;

-- 调用方隔离：控制台默认调用方（走账号登录，不使用客户端密钥）。
INSERT INTO api_client (client_id, name, secret_hash, enabled)
VALUES ('console', '控制台', NULL, 1)
ON CONFLICT (client_id) DO NOTHING;

-- 入站身份联邦：本地账号的外部身份即用户名。
INSERT INTO user_identity (provider, external_user_id, user_id)
SELECT 'local', username, id FROM app_user
ON CONFLICT (provider, external_user_id) DO NOTHING;

-- 模型配置种子：保留默认供应商地址与模型名，密钥为空（由管理员在管理后台「模型配置」填写；
-- 首次从旧版本升级时若 .env 仍带 LLM_API_KEY / EMBEDDING_API_KEY，启动会一次性导入数据库）。
INSERT INTO ai_model_config (capability, base_url, api_key, model)
VALUES ('chat', 'https://api.deepseek.com', '', 'deepseek-flash')
ON CONFLICT (capability) DO NOTHING;
INSERT INTO ai_model_config (capability, base_url, api_key, model)
VALUES ('embedding', 'https://api.siliconflow.cn', '', 'BAAI/bge-m3')
ON CONFLICT (capability) DO NOTHING;
