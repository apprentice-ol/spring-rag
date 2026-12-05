package com.jjx.customer.platform.delivery.runtime;

import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 活动对话流注册表（conversationId → 取消句柄）：支撑「停止生成」。
 *
 * <p>交付端在请求入口注册初始句柄（关交付流，覆盖追问/ops/降级等早期阶段），进入流式回答段后
 * 升级为完全体句柄（dispose LLM 流 + 部分回答落库 + 关交付流），请求收尾注销。
 * {@code POST /chat/cancel} 按会话取消——与前端 abort 本地 fetch 双保险：服务端取消能
 * 干净地完成流（前端按正常流结束处理），并在断连检测之外立即停掉 token 计费。</p>
 *
 * <p>单会话单活动流（同会话并发两条流本身是病态场景，后注册者覆盖前者）。</p>
 *
 * <p><b>多实例</b>：cancel 请求经 LB 可能落在未持有该流的实例上。取消时除本地执行外，经
 * Redis 广播（RTopic，负载 = conversationId）通知所有实例，各实例只取消自己持有的流；
 * 广播消息对本实例也会送达一次，此时句柄已移除、{@link #cancelLocal} 幂等返回 false。
 * 广播为尽力而为：本地已取消即停计费，远端收不到广播（Redis 抖动）最坏退化为旧行为
 * （流自然超时结束）。无 Redisson（单测环境）时退化为纯进程内行为。</p>
 */
@Slf4j
@Component
public class ActiveStreamRegistry {

    /** 取消广播 topic（消息负载 = conversationId） */
    public static final String CANCEL_TOPIC = "ragent:chat:stream-cancel";

    private final ConcurrentHashMap<String, Runnable> active = new ConcurrentHashMap<>();
    private final RedissonClient redissonClient;

    public ActiveStreamRegistry(ObjectProvider<RedissonClient> redissonClient) {
        this.redissonClient = redissonClient.getIfAvailable();
        if (this.redissonClient != null) {
            this.redissonClient.getTopic(CANCEL_TOPIC).addListener(String.class, (channel, conversationId) ->
                    cancelLocal(conversationId));
        }
    }

    /** 注册（同会话重复注册 = 覆盖为最新流的取消句柄）。 */
    public void register(String conversationId, Runnable cancel) {
        active.put(conversationId, cancel);
    }

    /** 请求收尾注销（不触发取消）。 */
    public void unregister(String conversationId) {
        active.remove(conversationId);
    }

    /** 取消该会话的活动流：本地执行 + 集群广播（其余实例取消各自持有的流）。 */
    public boolean cancel(String conversationId) {
        boolean cancelled = cancelLocal(conversationId);
        publishCancel(conversationId);
        return cancelled;
    }

    /** 取消全部活动流（停机 drain 用），返回本地实际取消的数量。 */
    public int cancelAll(String reason) {
        int count = 0;
        for (String conversationId : active.keySet().toArray(new String[0])) {
            if (cancelLocal(conversationId)) {
                count++;
                log.info("[对话取消] 停机 drain: conversationId={}, reason={}", conversationId, reason);
            }
        }
        return count;
    }

    /** 仅取消本实例持有的流（广播监听与停机 drain 走这里，避免二次广播）。 */
    private boolean cancelLocal(String conversationId) {
        Runnable cancel = active.remove(conversationId);
        if (cancel == null) {
            return false;
        }
        log.info("[对话取消] conversationId={}", conversationId);
        cancel.run();
        return true;
    }

    private void publishCancel(String conversationId) {
        if (redissonClient == null) {
            return;
        }
        try {
            redissonClient.getTopic(CANCEL_TOPIC).publish(conversationId);
        } catch (Exception e) {
            // 广播失败不阻断本地取消结果：最坏退化为旧的单机行为
            log.warn("[对话取消] 集群广播失败: conversationId={}, {}", conversationId, e.getMessage());
        }
    }
}
