package io.github.renhaowan.platform.gateway.registry;

import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.List;

/**
 * OpenAPI 3.0 JSON → 工具定义解析。
 * <p>
 * 映射规则：operationId 或 method_path 生成模型可见工具名（统一带来源命名空间，
 * 格式 {@code <来源>__<动作>}）；HTTP 方法与归一化路径生成稳定接口身份 operationKey；
 * summary/description→描述；path 参数填充 url_template 占位符；query 参数与
 * requestBody(application/json) 合并生成 inputSchema。
 * <p>
 * 权限与确认声明是可选的契约建议值：读取业务系统自带的扩展字段 {@code x-required-permission}
 * 与 {@code x-require-confirm}（DELETE 方法默认视为敏感）。平台不猜测接口语义；
 * 没有声明时管理员可在工具目录配置生效策略。
 */
public interface OpenApiImportService {

    List<ToolDefinition> parse(String gatewayId, String sourceKey, String openApiJson, String baseUrlOverride);
}
