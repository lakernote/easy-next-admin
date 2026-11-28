package com.laker.admin.module.assistant.agent;

import com.laker.admin.module.assistant.conversation.AiConversation;
import com.laker.admin.module.assistant.conversation.ConversationService;
import com.laker.admin.module.assistant.dto.ChatRequest;
import com.laker.admin.module.assistant.dto.ChatResponse;
import com.laker.admin.module.assistant.hitl.PendingAction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * 一轮对话的入口，串起四步：读状态 → 组装上下文 → Agent Loop → 存状态。
 */
@Slf4j
@Service
public class AssistantAgent {
    private final ConversationService conversations;
    private final PromptBuilder promptBuilder;
    private final AgentLoop loop;

    public AssistantAgent(ConversationService conversations, PromptBuilder promptBuilder, AgentLoop loop) {
        this.conversations = conversations;
        this.promptBuilder = promptBuilder;
        this.loop = loop;
    }

    /** @param context conversationId 可为空，本方法会补上 */
    public ChatResponse chat(ChatRequest request, AgentContext context, AgentListener listener) {
        // 1. 读状态：会话、历史、待处理草稿
        AiConversation conversation = conversations.openOrNew(request.conversationId(), context.userId(), request.message());
        AgentContext ctx = new AgentContext(context.userId(), context.userName(), conversation.getId(), context.now());
        PendingAction pending = conversations.pendingAction(conversation, ctx.now().toLocalDateTime());

        // 2. 组装上下文
        List<Message> messages = promptBuilder.build(ctx, pending,
                conversations.recentMessages(conversation.getId()), request.message());

        // 3. Agent Loop
        AgentResult result;
        try {
            result = loop.run(messages, ctx, listener);
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("Assistant turn failed, conversationId={}", conversation.getId(), e);
            result = AgentResult.failed("模型服务暂时不可用，请稍后重试。");
        }

        // 4. 存状态（用户停止时不会走到这里，本轮不落库）
        //    读 Tool 的“待补充”只保留一轮：本轮已回答（补齐后查过了，或用户换了话题）就清掉；写草稿保留到确认/取消/过期
        PendingAction active = result.action() != null ? result.action() : pending;
        boolean readCardDone = result.action() == null && pending != null && !pending.write()
                && result.status() == AgentResult.Status.ANSWERED;
        if (readCardDone) {
            conversations.clearPendingAction(conversation.getId(), pending.id());
            active = null;
        }
        conversations.saveTurn(conversation, request.message(), result, ctx.now().toLocalDateTime());
        return ChatResponse.of(conversation.getId(), result, active);
    }
}
