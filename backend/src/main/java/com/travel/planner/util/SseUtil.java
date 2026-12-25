package com.travel.planner.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE 事件推送工具：统一 JSON 序列化与安全发送。
 * <p>
 * 位于推送链路末端：ChatController / AgentController 创建 SseEmitter 后，
 * ChatService、AgentService 在 sseExecutor 虚拟线程上回调本类把过程数据推给浏览器；
 * 前端用 fetch + ReadableStream 逐行解析 event:/data: 帧（见 static/js/app.js）。
 * <p>
 * 发送失败不再被完全静默吞掉：{@link #send} 返回布尔值并记录 debug 日志，
 * 供 ReAct Agent 这类多轮流程感知客户端断开、及时终止循环，避免在死连接上继续烧模型轮次。
 */
public final class SseUtil {

    private static final Logger log = LoggerFactory.getLogger(SseUtil.class);

    // ObjectMapper 完成配置后线程安全，共享单例即可支撑多条虚拟线程并发序列化
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SseUtil() {
    }

    /**
     * 发送命名事件，返回是否发送成功。
     *
     * @param emitter 目标 SSE 连接，为 null（如上游创建失败）时直接返回 false，调用方无需判空
     * @param event   事件名，前端按名分发：token=对话增量文本；round/thought/action/observation=Agent 推理过程；
     *                final=最终行程结果；done=正常收尾；error=失败提示（携带面向用户的文案）
     * @param data    事件负载；字符串原样 JSON 序列化，Map 等对象经 ObjectMapper 转为 JSON 对象
     * @return true 表示已成功写入连接；false 表示 emitter 为 null 或写入失败（客户端断开/超时）。
     *         多轮流程应据此终止，避免对死连接继续推送、空耗模型调用
     */
    public static boolean send(SseEmitter emitter, String event, Object data) {
        if (emitter == null) {
            return false;
        }
        String payload;
        try {
            // 先手动序列化为 JSON 字符串再发送：若对象存在 Jackson 无法处理的结构（如循环引用），
            // 异常同样落入下方 catch，保证"推送失败绝不影响业务线程"的契约
            payload = MAPPER.writeValueAsString(data);
        } catch (Exception e) {
            log.debug("SSE 事件 [{}] 序列化失败: {}", event, e.toString());
            return false;
        }
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(event).data(payload));
            }
            return true;
        } catch (Exception e) {
            // 客户端已断开或连接超时：记 debug 日志并把失败返回给调用方，由调用方决定是否终止循环。
            // 此处不主动 complete()，连接释放仍由调用方或容器超时负责
            log.debug("SSE 事件 [{}] 推送失败（客户端可能已断开）: {}", event, e.toString());
            return false;
        }
    }

    /** 发送心跳注释帧（与 send 共享同一 emitter 监视器锁，防止多线程并发写损坏流）。 */
    public static boolean sendHeartbeat(SseEmitter emitter) {
        if (emitter == null) {
            return false;
        }
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().comment("hb"));
            }
            return true;
        } catch (Exception e) {
            log.debug("SSE 心跳推送失败（客户端可能已断开）: {}", e.toString());
            return false;
        }
    }

    /**
     * 安全关闭 SSE 连接；emitter 为 null 或连接已断开时抛出的异常均被吞掉，
     * 可在 finally 或错误分支放心重复调用。
     *
     * @param emitter 待关闭的 SSE 连接，null 时直接返回
     */
    public static void complete(SseEmitter emitter) {
        if (emitter == null) {
            return;
        }
        try {
            emitter.complete();
        } catch (Exception ignored) {
        }
    }
}
