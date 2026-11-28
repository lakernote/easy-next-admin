package com.laker.admin.module.assistant.controller;

import com.laker.admin.module.assistant.agent.AgentListener;
import com.laker.admin.module.assistant.dto.ChatStreamEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把 Agent 的进度写进 SSE。浏览器断开（停止/关页/超时）后 {@link #cancelled()} 返回 true，
 * Agent Loop 在下一个检查点停止。
 */
@Slf4j
class SseAgentListener implements AgentListener {
    private final SseEmitter emitter;
    private final AtomicBoolean connected = new AtomicBoolean(true);
    private volatile ScheduledFuture<?> heartbeat;

    SseAgentListener(SseEmitter emitter) {
        this.emitter = emitter;
        emitter.onCompletion(this::disconnect);
        emitter.onTimeout(this::disconnect);
        emitter.onError(e -> disconnect());
    }

    @Override
    public void progress(String text) {
        send(ChatStreamEvent.progress(text));
    }

    @Override
    public void delta(String text) {
        send(ChatStreamEvent.delta(text));
    }

    @Override
    public boolean cancelled() {
        return !connected.get();
    }

    void send(ChatStreamEvent event) {
        send(SseEmitter.event().name(event.event()).data(event));
    }

    /** 定时发 SSE 注释行，防止网关因空闲断开长连接。 */
    void startHeartbeat(TaskScheduler scheduler, Duration interval) {
        heartbeat = scheduler.scheduleAtFixedRate(() -> send(SseEmitter.event().comment("heartbeat")), interval);
        if (!connected.get()) {
            stopHeartbeat();
        }
    }

    void complete() {
        if (connected.getAndSet(false)) {
            emitter.complete();
        }
        stopHeartbeat();
    }

    private synchronized void send(SseEmitter.SseEventBuilder event) {
        if (!connected.get()) {
            return;
        }
        try {
            emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            log.debug("Assistant SSE client disconnected: {}", e.getClass().getSimpleName());
            disconnect();
        }
    }

    private void disconnect() {
        connected.set(false);
        stopHeartbeat();
    }

    private void stopHeartbeat() {
        ScheduledFuture<?> future = heartbeat;
        if (future != null) {
            future.cancel(false);
        }
    }
}
