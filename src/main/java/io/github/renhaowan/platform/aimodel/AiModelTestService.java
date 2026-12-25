package io.github.renhaowan.platform.aimodel;

import java.util.Map;

/**
 * 模型连接测试：在管理后台保存/切换模型前直接验证接口地址、API Key、模型名称是否可用，
 * 并顺带探测模型是否支持工具调用（平台 ReAct 链路依赖 function calling）。
 */
public interface AiModelTestService {

    /** 工具调用探测结果。 */
    enum ToolCalling {
        /** 模型返回了工具调用，可用 */
        SUPPORTED,
        /** 带工具定义的请求被拒绝，模型或接口不支持工具调用 */
        UNSUPPORTED,
        /** 对话请求成功但模型没有发起工具调用，无法确认 */
        UNKNOWN
    }

    /** 测试命令：{@code id} 存在且 {@code apiKey} 留空时复用该已保存配置的密钥；传了密钥则优先用传入值。 */
    record TestCommand(Long id, String baseUrl, String model, String apiKey, Map<String, Object> extraBody) {
    }

    record TestResult(boolean ok, long latencyMs, String reply, ToolCalling toolCalling, String message) {
    }

    TestResult test(TestCommand command);
}
