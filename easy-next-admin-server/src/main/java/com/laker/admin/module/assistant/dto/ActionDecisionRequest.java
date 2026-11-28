package com.laker.admin.module.assistant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 用户在确认卡片上点击“确认”或“取消”。 */
public record ActionDecisionRequest(@NotNull Long conversationId,
                                    @NotBlank String actionId,
                                    @NotNull Decision decision,
                                    @Size(max = 200) String reason) {

    public enum Decision {
        CONFIRM, CANCEL
    }
}
