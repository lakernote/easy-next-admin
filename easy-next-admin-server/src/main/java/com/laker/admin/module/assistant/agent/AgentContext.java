package com.laker.admin.module.assistant.agent;

import java.time.ZonedDateTime;

/**
 * 一轮对话的运行上下文，由服务端生成，模型不能修改。
 *
 * @param now 本轮请求时间（带时区），用于把“明天”“下周一”换算成具体日期
 */
public record AgentContext(Long userId, String userName, Long conversationId, ZonedDateTime now) {
}
