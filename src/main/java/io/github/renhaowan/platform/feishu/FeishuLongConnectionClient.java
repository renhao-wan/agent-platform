package io.github.renhaowan.platform.feishu;

import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.event.cardcallback.P2CardActionTriggerHandler;
import com.lark.oapi.event.cardcallback.model.P2CardActionTrigger;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse;
import com.lark.oapi.service.im.ImService;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * 飞书长连接客户端：随主应用启动（同进程，不另起服务），订阅
 * {@code im.message.receive_v1} 与 {@code card.action.trigger}。
 * <p>
 * 消息事件立即丢给独立入站线程池（不阻塞 SDK 的 WebSocket 线程，也不占用 agent-loop 线程）；
 * 卡片回调必须 3 秒内应答，直接在 SDK 回调线程里完成内存校验并返回 toast。
 * 启动失败按 {@code reconnect-delay-ms} 重试；连上后断线重连由 SDK 负责。
 */
@Slf4j
@Component
@Conditional(FeishuConfiguredCondition.class)
public class FeishuLongConnectionClient implements SmartLifecycle {

    private final FeishuProperties properties;
    private final FeishuMessageHandler messageHandler;
    private final FeishuCardCallbackHandler cardCallbackHandler;
    private final EventDispatcher eventDispatcher;
    private final ThreadPoolExecutor inboundExecutor;
    private final ExecutorService wsExecutor;
    private volatile com.lark.oapi.ws.Client wsClient;
    private volatile boolean running;
    private volatile boolean closed;

    public FeishuLongConnectionClient(FeishuProperties properties,
                                      FeishuMessageHandler messageHandler,
                                      FeishuCardCallbackHandler cardCallbackHandler) {
        this.properties = properties;
        this.messageHandler = messageHandler;
        this.cardCallbackHandler = cardCallbackHandler;
        AtomicInteger inboundSeq = new AtomicInteger();
        int workers = Math.max(1, properties.getInboundWorkers());
        this.inboundExecutor = new ThreadPoolExecutor(
                workers, workers, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(Math.max(1, properties.getInboundQueueCapacity())),
                r -> {
                    Thread thread = new Thread(r, "feishu-inbound-" + inboundSeq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        this.wsExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "feishu-ws-starter");
            thread.setDaemon(true);
            return thread;
        });
        this.eventDispatcher = EventDispatcher.newBuilder("", "")
                .onP2MessageReceiveV1(new ImService.P2MessageReceiveV1Handler() {
                    @Override
                    public void handle(P2MessageReceiveV1 event) {
                        onMessageEvent(event);
                    }
                })
                .onP2CardActionTrigger(new P2CardActionTriggerHandler() {
                    @Override
                    public P2CardActionTriggerResponse handle(P2CardActionTrigger event) {
                        return cardCallbackHandler.handle(event);
                    }
                })
                .build();
    }

    private void onMessageEvent(P2MessageReceiveV1 event) {
        FeishuMessageEvent parsed;
        try {
            parsed = FeishuSdkEventParser.parseMessage(event);
        } catch (Exception e) {
            log.warn("解析飞书消息事件失败：{}", e.getMessage());
            return;
        }
        if (parsed == null) {
            return;
        }
        try {
            inboundExecutor.execute(() -> {
                try {
                    messageHandler.handle(parsed);
                } catch (Exception e) {
                    log.error("飞书消息处理异常 messageId={}：{}", parsed.messageId(), e.getMessage(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("飞书入站队列已满，丢弃事件 messageId={}", parsed.messageId());
        }
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        running = true;
        closed = false;
        if (!properties.isLongConnectionEnabled()) {
            log.info("飞书长连接已关闭（platform.feishu.long-connection-enabled=false）");
            return;
        }
        wsExecutor.execute(this::runWsLoop);
    }

    private void runWsLoop() {
        while (!closed) {
            com.lark.oapi.ws.Client client = null;
            try {
                client = new com.lark.oapi.ws.Client.Builder(
                        properties.getAppId(), properties.getAppSecret())
                        .eventHandler(eventDispatcher)
                        .domain(stripTrailingSlash(properties.getOpenBaseUrl()))
                        .onReconnecting(() -> log.warn("飞书长连接重连中…"))
                        .onReconnected(() -> log.info("飞书长连接已重连"))
                        .build();
                wsClient = client;
                client.start();
                client.awaitReady(15_000);
                log.info("飞书长连接已就绪（appId={}）", mask(properties.getAppId()));
                return;
            } catch (Exception e) {
                if (closed) {
                    return;
                }
                // 超时/失败后必须关掉本轮客户端：SDK 的 autoReconnect 会让它在后台继续重连，
                // 网络恢复后会与下一轮新客户端同时在线、重复收事件
                closeQuietly(client);
                if (wsClient == client) {
                    wsClient = null;
                }
                log.warn("飞书长连接启动失败，{} ms 后重试：{}", properties.getReconnectDelayMs(), e.getMessage());
                try {
                    Thread.sleep(Math.max(1000L, properties.getReconnectDelayMs()));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Override
    public void stop() {
        closed = true;
        running = false;
        com.lark.oapi.ws.Client client = wsClient;
        wsClient = null;
        closeQuietly(client);
        wsExecutor.shutdownNow();
        inboundExecutor.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    private static void closeQuietly(com.lark.oapi.ws.Client client) {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (Exception e) {
            log.debug("关闭飞书长连接异常：{}", e.getMessage());
        }
    }

    private static String stripTrailingSlash(String url) {
        if (url == null || url.isBlank()) {
            return "https://open.feishu.cn";
        }
        return url.replaceAll("/+$", "");
    }

    private static String mask(String appId) {
        if (appId == null || appId.length() <= 6) {
            return "***";
        }
        return appId.substring(0, 3) + "***" + appId.substring(appId.length() - 3);
    }
}
