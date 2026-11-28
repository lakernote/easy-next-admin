package com.laker.admin.module.assistant.dto;

import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.hitl.UserChoice;

import java.time.LocalDateTime;

/**
 * 历史消息。
 *
 * @param actionActive action 是否仍是会话当前待处理的草稿；false 时前端只展示、不再给按钮
 */
public record MessageView(Long id,
                          String role, String content, String status,
                          PendingAction action, boolean actionActive, UserChoice choice,
                          LocalDateTime createdAt) {
}
