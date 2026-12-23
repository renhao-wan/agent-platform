package io.github.renhaowan.platform.agent;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Agent 运行时配置项（application.yml 的 platform.agent.*；
 * @ConfigurationProperties + @ConfigurationPropertiesScan 自动绑定与校验）。
 */
@Data
@ConfigurationProperties(prefix = "platform.agent")
public class AgentProperties {

    /** 工具层网关标识（工具定义按 gatewayId 分组，导入时指定） */
    private String gatewayId = "gw1";
    private int maxSteps = 8;
    /** 上下文裁剪阈值（粗估 token 数） */
    private int contextThreshold = 6000;
    private int confirmTimeoutSeconds = 300;
    /** SSE 空闲保活间隔；确认等待与长生成期间靠它避免代理按 idle timeout 断链。0 表示关闭。 */
    private long sseHeartbeatIntervalMs = 15_000;

    /** 大模型连接超时：供应商不可达时尽快失败，而不是占住 loop 线程。 */
    private int llmConnectTimeoutMs = 5000;
    /** 大模型读超时：覆盖一次完整生成，过短会截断正常的长回答。 */
    private int llmReadTimeoutMs = 120_000;
}
