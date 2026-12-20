package io.github.renhaowan.platform.feishu;

/** 飞书门面固定口径：身份提供方名称与调用方标识。 */
public final class FeishuConstants {

    public static final String PROVIDER = "feishu";
    /** 写入 chat_session / llm_usage 的调用方标识（与 JWT cid 分开：飞书适配器同进程直接标注）。 */
    public static final String CLIENT_ID = "feishu";

    private FeishuConstants() {
    }
}
