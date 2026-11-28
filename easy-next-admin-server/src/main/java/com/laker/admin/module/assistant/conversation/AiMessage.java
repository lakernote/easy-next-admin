package com.laker.admin.module.assistant.conversation;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 一条消息。role=USER 时 status / cardJson 为空。 */
@Data
@TableName("ai_message")
public class AiMessage {
    public static final String USER = "USER";
    public static final String ASSISTANT = "ASSISTANT";

    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;
    private Long conversationId;
    private Long userId;
    private String role;
    private String content;
    /** {@link com.laker.admin.module.assistant.agent.AgentResult.Status} 名称。 */
    private String status;
    /** 卡片快照：PendingAction 或 UserChoice 的 JSON，用于历史回放。 */
    private String cardJson;
    private LocalDateTime createdAt;
}
