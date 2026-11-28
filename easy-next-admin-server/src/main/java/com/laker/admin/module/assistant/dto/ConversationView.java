package com.laker.admin.module.assistant.dto;

import java.time.LocalDateTime;

public record ConversationView(Long id,
                               String title,
                               LocalDateTime lastMessageAt) {
}
