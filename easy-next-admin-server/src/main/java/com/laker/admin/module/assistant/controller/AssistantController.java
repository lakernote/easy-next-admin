package com.laker.admin.module.assistant.controller;

import com.laker.admin.common.exception.BusinessException;
import com.laker.admin.common.exception.ErrorCode;
import com.laker.admin.common.model.PageResponse;
import com.laker.admin.common.model.Response;
import com.laker.admin.infrastructure.audit.EasyAudit;
import com.laker.admin.infrastructure.ratelimit.EasyRateLimit;
import com.laker.admin.infrastructure.ratelimit.EasyRateLimitType;
import com.laker.admin.infrastructure.security.annotation.EasyPermission;
import com.laker.admin.infrastructure.security.context.EasySecurityContext;
import com.laker.admin.infrastructure.security.model.AuthPrincipal;
import com.laker.admin.infrastructure.security.permission.EasyPermissions;
import com.laker.admin.module.assistant.agent.AgentContext;
import com.laker.admin.module.assistant.agent.AssistantAgent;
import com.laker.admin.module.assistant.config.AssistantConfiguration;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.conversation.ConversationService;
import com.laker.admin.module.assistant.dto.ActionDecisionRequest;
import com.laker.admin.module.assistant.dto.ChatRequest;
import com.laker.admin.module.assistant.dto.ChatResponse;
import com.laker.admin.module.assistant.dto.ChatStreamEvent;
import com.laker.admin.module.assistant.dto.ConversationView;
import com.laker.admin.module.assistant.dto.MessageView;
import com.laker.admin.module.assistant.hitl.ActionDecisionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

@Slf4j
@Tag(name = "智能助手")
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    private final AssistantAgent agent;
    private final ActionDecisionService decisionService;
    private final ConversationService conversations;
    private final TaskExecutor streamExecutor;
    private final TaskScheduler heartbeatScheduler;
    private final AssistantProperties.Runtime runtime;

    public AssistantController(AssistantAgent agent,
                               ActionDecisionService decisionService,
                               ConversationService conversations,
                               @Qualifier(AssistantConfiguration.STREAM_EXECUTOR_BEAN) TaskExecutor streamExecutor,
                               @Qualifier(AssistantConfiguration.HEARTBEAT_SCHEDULER_BEAN) TaskScheduler heartbeatScheduler,
                               AssistantProperties properties) {
        this.agent = agent;
        this.decisionService = decisionService;
        this.conversations = conversations;
        this.streamExecutor = streamExecutor;
        this.heartbeatScheduler = heartbeatScheduler;
        this.runtime = properties.getRuntime();
    }

    @PostMapping(value = "/chat/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @EasyPermission(EasyPermissions.Assistant.CHAT)
    @EasyRateLimit(key = "assistant:turn", limit = 20, timeWindow = 1, timeUnit = TimeUnit.MINUTES,
            type = EasyRateLimitType.USER, message = "助手请求过于频繁，请稍后再试")
    @EasyAudit(module = "智能助手", action = "发送对话")
    @Operation(summary = "发送消息，SSE 返回 progress / delta / done / error 事件")
    public SseEmitter chat(@Valid @RequestBody ChatRequest request) {
        AuthPrincipal principal = EasySecurityContext.getPrincipal();
        AgentContext context = contextOf(principal, request.conversationId());
        SseEmitter emitter = new SseEmitter(runtime.getStreamTimeout().toMillis());
        SseAgentListener listener = new SseAgentListener(emitter);
        try {
            streamExecutor.execute(() -> {
                // 工作线程没有登录上下文，显式设置；写 Tool 等业务代码依赖它识别当前用户
                EasySecurityContext.setPrincipal(principal);
                try {
                    listener.send(ChatStreamEvent.done(agent.chat(request, context, listener)));
                } catch (CancellationException e) {
                    log.debug("Assistant turn cancelled by client");
                } catch (BusinessException e) {
                    listener.send(ChatStreamEvent.error(e.getMessage()));
                } catch (RuntimeException e) {
                    log.warn("Assistant turn failed", e);
                    listener.send(ChatStreamEvent.error("助手执行失败，请稍后重试"));
                } finally {
                    listener.complete();
                    EasySecurityContext.clear();
                }
            });
        } catch (TaskRejectedException e) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "助手当前繁忙，请稍后再试");
        }
        listener.startHeartbeat(heartbeatScheduler, runtime.getHeartbeatInterval());
        return emitter;
    }

    @PostMapping("/actions/decide")
    @EasyPermission(EasyPermissions.Assistant.CHAT)
    @EasyAudit(module = "智能助手", action = "确认或取消草稿")
    @Operation(summary = "确认或取消写操作草稿，不经过模型")
    public Response<ChatResponse> decide(@Valid @RequestBody ActionDecisionRequest request) {
        AgentContext context = contextOf(EasySecurityContext.getPrincipal(), request.conversationId());
        return Response.ok(decisionService.decide(request, context));
    }

    @GetMapping("/conversations")
    @EasyPermission(EasyPermissions.Assistant.CHAT)
    @Operation(summary = "分页查询我的会话")
    public PageResponse<ConversationView> conversations(@RequestParam(defaultValue = "1") long page,
                                                        @RequestParam(defaultValue = "20") long limit) {
        return conversations.page(EasySecurityContext.getUserId(), page, Math.min(limit, 100));
    }

    @GetMapping("/conversations/{id}/messages")
    @EasyPermission(EasyPermissions.Assistant.CHAT)
    @Operation(summary = "查询会话消息")
    public Response<List<MessageView>> messages(@PathVariable Long id) {
        return Response.ok(conversations.messages(id, EasySecurityContext.getUserId()));
    }

    @DeleteMapping("/conversations/{id}")
    @EasyPermission(EasyPermissions.Assistant.CHAT)
    @EasyAudit(module = "智能助手", action = "删除对话")
    @Operation(summary = "删除会话及其消息")
    public Response<Void> delete(@PathVariable Long id) {
        conversations.delete(id, EasySecurityContext.getUserId());
        return Response.ok();
    }

    private static AgentContext contextOf(AuthPrincipal principal, Long conversationId) {
        String name = principal.getNickName() == null || principal.getNickName().isBlank()
                ? principal.getUserName() : principal.getNickName();
        return new AgentContext(principal.getUserId(), name, conversationId, ZonedDateTime.now());
    }
}
