package com.laker.admin.module.assistant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** @param conversationId 为空表示新建会话 */
public record ChatRequest(@NotBlank @Size(max = 2000) String message, Long conversationId) {
}
