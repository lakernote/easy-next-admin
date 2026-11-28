package com.laker.admin.module.assistant.dto;

import com.laker.admin.module.assistant.agent.AgentResult;
import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.hitl.UserChoice;

/**
 * 一轮对话的最终结果（SSE done 事件 / 确认接口的返回体）。
 *
 * @param status         ANSWERED / NEED_INPUT / NEED_CONFIRM / NEED_CHOICE / FAILED
 * @param action         NEED_INPUT、NEED_CONFIRM 时本轮新生成的卡片
 * @param choice         NEED_CHOICE 时的选项
 * @param activeActionId 本轮结束后会话上仍待处理的卡片 id（可能是本轮的，也可能是之前保留的草稿）；
 *                       null 表示没有。前端以它为准决定哪张卡片有按钮
 */
public record ChatResponse(Long conversationId,
                           String status, String reply, PendingAction action, UserChoice choice,
                           String activeActionId) {

    public static ChatResponse of(Long conversationId, AgentResult result, PendingAction active) {
        return new ChatResponse(conversationId, result.status().name(), result.reply(), result.action(), result.choice(),
                active == null ? null : active.id());
    }
}
