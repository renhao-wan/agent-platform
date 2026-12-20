-- 只在空数据卷首次启动时执行（docker-entrypoint-initdb.d）：
-- 同一 PostgreSQL 实例两个 database——主库 knowledge 由 POSTGRES_DB 创建，业务库 agent_platform 在这里创建。
-- 已有旧数据卷不会重跑本脚本，本地需删除旧卷后重建（开发数据不迁移）。
\getenv db_user POSTGRES_USER
\getenv db_name POSTGRES_DB

COMMENT ON DATABASE :"db_name" IS '知识库：文档切块、pgvector 向量与检索审计';

CREATE DATABASE agent_platform
    WITH OWNER :"db_user"
         ENCODING 'UTF8'
         TEMPLATE template0
         CONNECTION LIMIT -1;

\connect agent_platform
COMMENT ON DATABASE agent_platform IS 'agent-platform 业务库：工具注册/会话/用量/RBAC/用户映射/调用方/入站身份';
