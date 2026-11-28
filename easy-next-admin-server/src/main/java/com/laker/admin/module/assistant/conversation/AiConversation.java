package com.laker.admin.module.assistant.conversation;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 会话。pendingAction* 保存当前待确认/待补充的写操作（每个会话最多一个）。 */
@Data
@TableName("ai_conversation")
public class AiConversation {
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private String title;
    private String pendingActionId;
    private String pendingActionJson;
    private LocalDateTime lastMessageAt;
    private LocalDateTime createdAt;
}
