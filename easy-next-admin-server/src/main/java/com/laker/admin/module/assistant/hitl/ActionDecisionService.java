package com.laker.admin.module.assistant.hitl;

import com.laker.admin.common.exception.BusinessException;
import com.laker.admin.common.exception.ErrorCode;
import com.laker.admin.module.assistant.agent.AgentContext;
import com.laker.admin.module.assistant.agent.AgentResult;
import com.laker.admin.module.assistant.conversation.AiConversation;
import com.laker.admin.module.assistant.conversation.ConversationService;
import com.laker.admin.module.assistant.dto.ActionDecisionRequest;
import com.laker.admin.module.assistant.dto.ChatResponse;
import com.laker.admin.module.assistant.tool.ToolRegistry;
import com.laker.admin.module.assistant.tool.WriteTool;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 卡片上的“确认 / 取消（跳过）”：用户点按钮直接走这里，<b>不经过模型</b>。
 *
 * <pre>
 * 1. 校验会话归属 + actionId 与会话当前卡片一致；CONFIRM 还要求卡片可确认
 * 2. CAS 清除卡片（并发/重复点击只有一次成功）
 * 3. CONFIRM → WriteTool.commit(args)（重新校验后写入）；CANCEL → 不执行
 * 4. 保存“用户动作 + 结果”两条消息
 * </pre>
 * 整个方法一个事务：commit 抛异常时草稿清除一起回滚，用户可以重试或取消。
 */
@Service
public class ActionDecisionService {
    private final ConversationService conversations;
    private final ToolRegistry tools;

    public ActionDecisionService(ConversationService conversations, ToolRegistry tools) {
        this.conversations = conversations;
        this.tools = tools;
    }

    @Transactional(rollbackFor = Exception.class)
    public ChatResponse decide(ActionDecisionRequest request, AgentContext context) {
        LocalDateTime now = context.now().toLocalDateTime();
        AiConversation conversation = conversations.requireOwned(request.conversationId(), context.userId());
        PendingAction action = conversations.pendingAction(conversation, now);
        if (action == null || !action.id().equals(request.actionId())) {
            throw new BusinessException(ErrorCode.CONCURRENT_OPERATION, "该操作已处理或已过期，请重新发起");
        }
        boolean confirm = request.decision() == ActionDecisionRequest.Decision.CONFIRM;
        if (confirm && !action.confirmable()) {
            throw new BusinessException(action.question());
        }
        if (!conversations.clearPendingAction(conversation.getId(), action.id())) {
            throw new BusinessException(ErrorCode.CONCURRENT_OPERATION, "该操作已处理或已过期，请重新发起");
        }

        String userText;
        String reply;
        if (confirm) {
            WriteTool tool = tools.find(action.tool())
                    .filter(WriteTool.class::isInstance)
                    .map(WriteTool.class::cast)
                    .orElseThrow(() -> new BusinessException("工具不存在：" + action.tool()));
            userText = "确认「" + action.title() + "」";
            try {
                reply = tool.commit(action.args(), context);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(e.getMessage());
            }
        } else {
            String verb = action.write() ? "取消" : "跳过";
            userText = verb + "「" + action.title() + "」" + (hasText(request.reason()) ? "：" + request.reason() : "");
            reply = "已" + verb + "「" + action.title() + "」" + (action.write() ? "，没有提交任何数据。" : "。");
        }
        conversations.saveDecision(conversation, userText, reply, now);
        return new ChatResponse(conversation.getId(), AgentResult.Status.ANSWERED.name(), reply, null, null);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
