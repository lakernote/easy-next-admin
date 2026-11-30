package com.laker.admin.module.assistant.dto;

import com.laker.admin.module.assistant.agent.AgentResult;
import com.laker.admin.module.assistant.hitl.PendingAction;

/**
 * 一轮对话的最终结果（SSE done 事件 / 确认接口的返回体）。
 *
 * @param status         ANSWERED / WAITING / FAILED
 * @param action         WAITING 时本轮新生成的卡片
 * @param activeActionId 本轮结束后会话上仍待处理的卡片 id（可能是本轮的，也可能是之前保留的草稿）；
 *                       null 表示没有。前端以它为准决定哪张卡片可操作
 */
public record ChatResponse(Long conversationId, String status, String reply, PendingAction action,
                           String activeActionId) {

    public static ChatResponse of(Long conversationId, AgentResult result, PendingAction active) {
        return new ChatResponse(conversationId, result.status().name(), result.reply(), result.action(),
                active == null ? null : active.id());
    }
}
