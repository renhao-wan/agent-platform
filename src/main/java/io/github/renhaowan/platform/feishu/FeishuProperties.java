package io.github.renhaowan.platform.feishu;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 飞书机器人门面配置（application.yml 的 platform.feishu.*）。
 * 未配置 appId / appSecret 时整个飞书门面不装配，平台照常启动（与身份交换 provider 同一份凭证）。
 */
@Data
@ConfigurationProperties(prefix = "platform.feishu")
public class FeishuProperties {

    /** 总开关；关闭后不装配飞书门面（即使填了 appId/appSecret）。 */
    private boolean enabled = true;
    private String appId = "";
    private String appSecret = "";
    /** 飞书 Open API 域名；测试可指向 WireMock。 */
    private String openBaseUrl = "https://open.feishu.cn";
    /** 是否启动长连接客户端（关闭时只保留 API 组件，便于本地联调或只走回调的其他部署形态）。 */
    private boolean longConnectionEnabled = true;
    /** 长连接启动失败后的重试间隔。 */
    private long reconnectDelayMs = 30_000;

    /** 事件幂等去重：event_id / message_id 在 TTL 内只处理一次（单实例内存实现）。 */
    private long eventDedupTtlSeconds = 600;
    private int eventDedupMaxEntries = 4096;

    /** CardKit 流式刷新合并间隔：高频事件合并为一次全量文本更新（单卡操作上限 10 次/秒）。 */
    private long cardFlushIntervalMs = 500;
    /** 卡片单元素文本上限（UTF-8 字节）：整张卡上限 30KB，留出卡片结构余量。 */
    private int statusMaxBytes = 3000;
    private int answerMaxBytes = 16_000;
    /** 卡片状态区只保留最近 N 条进度（前面标更早省略条数），避免长流程把最新进度截掉。 */
    private int statusRecentLines = 6;
    /** 长回答超出卡片正文后，剩余内容按块补发文本消息的每块字节上限。 */
    private int answerChunkMaxBytes = 20_000;

    /** 入站事件处理线程池：与对话循环线程池分开，避免发卡片等网络 IO 占用 agent-loop 线程。 */
    private int inboundWorkers = 2;
    private int inboundQueueCapacity = 64;
    /** 同一用户入站消息限流（条/秒）：飞书对同用户发消息 5 QPS，超速直接丢弃并记日志。 */
    private int inboundMaxMessagesPerSecondPerUser = 5;
    /** 限流提示冷却秒数：超速丢弃时每个用户冷却期内只提示一次，避免放大成消息风暴。 */
    private long rateLimitNoticeCooldownSeconds = 10;
    /** 确认超时后更新确认卡片文案的延迟（毫秒），与 platform.agent.confirm-timeout-seconds 对齐、略晚。 */
    private long confirmTimeoutNoticeDelayMs = 302_000L;
}
