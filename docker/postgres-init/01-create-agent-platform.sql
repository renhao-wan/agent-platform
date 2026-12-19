-- 只在空数据卷首次启动时执行：同实例两个 database（业务库 agent_platform、知识库 knowledge）。
-- 已有旧数据卷不会重跑本脚本，本地需删除旧卷后重建（开发数据不迁移）。
CREATE DATABASE agent_platform;
