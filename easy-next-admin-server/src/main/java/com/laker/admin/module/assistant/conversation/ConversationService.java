package com.laker.admin.module.assistant.conversation;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.laker.admin.common.exception.BusinessException;
import com.laker.admin.common.exception.ErrorCode;
import com.laker.admin.common.model.PageResponse;
import com.laker.admin.infrastructure.json.EasyJsonCodec;
import com.laker.admin.module.assistant.agent.AgentResult;
import com.laker.admin.module.assistant.agent.PromptBuilder;
import com.laker.admin.module.assistant.conversation.mapper.AiConversationMapper;
import com.laker.admin.module.assistant.conversation.mapper.AiMessageMapper;
import com.laker.admin.module.assistant.dto.ConversationView;
import com.laker.admin.module.assistant.dto.MessageView;
import com.laker.admin.module.assistant.hitl.PendingAction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 对话状态：会话、消息、当前待处理草稿（PendingAction）。
 *
 * <p>这是助手唯一的状态存储：模型本身无状态，每轮都从这里读出历史和草稿重新组装上下文。</p>
 */
@Service
public class ConversationService {
    private static final int TITLE_LENGTH = 30;

    private final AiConversationMapper conversationMapper;
    private final AiMessageMapper messageMapper;
    private final EasyJsonCodec json;

    public ConversationService(AiConversationMapper conversationMapper, AiMessageMapper messageMapper,
                               EasyJsonCodec json) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.json = json;
    }

    /** 打开已有会话；id 为空时返回一个尚未入库的新会话（本轮成功后在 {@link #saveTurn} 中插入）。 */
    public AiConversation openOrNew(Long id, Long userId, String firstMessage) {
        if (id != null) {
            return requireOwned(id, userId);
        }
        AiConversation conversation = new AiConversation();
        conversation.setId(IdWorker.getId());
        conversation.setUserId(userId);
        String title = firstMessage.strip().replaceAll("\\s+", " ");
        conversation.setTitle(title.length() > TITLE_LENGTH ? title.substring(0, TITLE_LENGTH) : title);
        return conversation;
    }

    public AiConversation requireOwned(Long id, Long userId) {
        AiConversation conversation = conversationMapper.selectById(id);
        if (conversation == null || !Objects.equals(conversation.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在");
        }
        return conversation;
    }

    /** 最近几轮历史（时间正序），跳过失败的回复，避免把错误提示当成上下文。 */
    public List<AiMessage> recentMessages(Long conversationId) {
        List<AiMessage> latest = new ArrayList<>(messageMapper.selectList(Wrappers.<AiMessage>lambdaQuery()
                .eq(AiMessage::getConversationId, conversationId)
                .and(q -> q.isNull(AiMessage::getStatus)
                        .or().ne(AiMessage::getStatus, AgentResult.Status.FAILED.name()))
                .orderByDesc(AiMessage::getId)
                .last("limit " + PromptBuilder.HISTORY_LIMIT)));
        Collections.reverse(latest);
        return latest;
    }

    /** 当前待处理草稿；过期视为没有。 */
    public PendingAction pendingAction(AiConversation conversation, LocalDateTime now) {
        if (conversation.getPendingActionJson() == null) {
            return null;
        }
        PendingAction action = json.fromJson(conversation.getPendingActionJson(), PendingAction.class);
        return action.expired(now) ? null : action;
    }

    /**
     * 保存一轮对话：用户消息 + 助手回复。
     * 本轮产生了新草稿就覆盖会话上的草稿；否则保留原草稿（用户中途问别的问题，草稿仍可确认）。
     * 覆盖时做 CAS：只有会话上的草稿仍是本轮开始时读到的那张，才写入新版。否则说明期间已被确认 / 取消，
     * 慢一拍返回的模型结果不能把草稿写回来（否则同一份申请可能被提交两次）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void saveTurn(AiConversation conversation, String userMessage, AgentResult result, LocalDateTime now) {
        String actionId = result.action() == null ? null : result.action().id();
        String actionJson = result.action() == null ? null : json.toJson(result.action());
        if (conversation.getCreatedAt() == null) {
            conversation.setPendingActionId(actionId);
            conversation.setPendingActionJson(actionJson);
            conversation.setLastMessageAt(now);
            conversation.setCreatedAt(now);
            conversationMapper.insert(conversation);
        } else {
            // 只更新需要的列；写新草稿时以本轮开始读到的草稿 id 做 CAS
            String expected = conversation.getPendingActionId();
            int updated = conversationMapper.update(null, Wrappers.<AiConversation>lambdaUpdate()
                    .set(AiConversation::getLastMessageAt, now)
                    .set(actionId != null, AiConversation::getPendingActionId, actionId)
                    .set(actionId != null, AiConversation::getPendingActionJson, actionJson)
                    .eq(AiConversation::getId, conversation.getId())
                    .isNull(actionId != null && expected == null, AiConversation::getPendingActionId)
                    .eq(actionId != null && expected != null, AiConversation::getPendingActionId, expected));
            if (actionId != null && updated != 1) {
                throw new BusinessException(ErrorCode.CONCURRENT_OPERATION, "草稿已在别处处理，本次修改未保存，请刷新后重试");
            }
        }
        insertMessage(conversation, AiMessage.USER, userMessage, null, null, now);
        insertMessage(conversation, AiMessage.ASSISTANT, result.reply(), result.status().name(), result.action(), now);
    }

    /**
     * 原子地清除草稿：只有 pending_action_id 仍等于 actionId 时才成功。
     * 重复点击、并发点击时只有一次能返回 true。
     */
    public boolean clearPendingAction(Long conversationId, String actionId) {
        return conversationMapper.update(null, Wrappers.<AiConversation>lambdaUpdate()
                .set(AiConversation::getPendingActionId, null)
                .set(AiConversation::getPendingActionJson, null)
                .eq(AiConversation::getId, conversationId)
                .eq(AiConversation::getPendingActionId, actionId)) == 1;
    }

    /** 保存一次按钮操作：用户动作文案 + 执行结果。 */
    public void saveDecision(AiConversation conversation, String userText, String reply, LocalDateTime now) {
        insertMessage(conversation, AiMessage.USER, userText, null, null, now);
        insertMessage(conversation, AiMessage.ASSISTANT, reply, AgentResult.Status.ANSWERED.name(), null, now);
        conversationMapper.update(null, Wrappers.<AiConversation>lambdaUpdate()
                .set(AiConversation::getLastMessageAt, now)
                .eq(AiConversation::getId, conversation.getId()));
    }

    public PageResponse<ConversationView> page(Long userId, long page, long limit) {
        Page<AiConversation> result = conversationMapper.selectPage(new Page<>(page, limit),
                Wrappers.<AiConversation>lambdaQuery()
                        .eq(AiConversation::getUserId, userId)
                        .orderByDesc(AiConversation::getLastMessageAt));
        return PageResponse.ok(result.getRecords().stream()
                .map(c -> new ConversationView(c.getId(), c.getTitle(), c.getLastMessageAt()))
                .toList(), result.getTotal());
    }

    public List<MessageView> messages(Long conversationId, Long userId) {
        AiConversation conversation = requireOwned(conversationId, userId);
        PendingAction current = pendingAction(conversation, LocalDateTime.now());
        return messageMapper.selectList(Wrappers.<AiMessage>lambdaQuery()
                        .eq(AiMessage::getConversationId, conversationId)
                        .orderByAsc(AiMessage::getId))
                .stream()
                .map(m -> toView(m, current))
                .toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long conversationId, Long userId) {
        requireOwned(conversationId, userId);
        messageMapper.delete(Wrappers.<AiMessage>lambdaQuery().eq(AiMessage::getConversationId, conversationId));
        conversationMapper.deleteById(conversationId);
    }

    private MessageView toView(AiMessage message, PendingAction current) {
        PendingAction action = message.getCardJson() == null ? null
                : json.fromJson(message.getCardJson(), PendingAction.class);
        boolean active = action != null && current != null && current.id().equals(action.id());
        return new MessageView(message.getId(), message.getRole(), message.getContent(), message.getStatus(),
                action, active, message.getCreatedAt());
    }

    private void insertMessage(AiConversation conversation, String role, String content, String status,
                               Object card, LocalDateTime now) {
        AiMessage message = new AiMessage();
        message.setConversationId(conversation.getId());
        message.setUserId(conversation.getUserId());
        message.setRole(role);
        message.setContent(content == null ? "" : content);
        message.setStatus(status);
        message.setCardJson(card == null ? null : json.toJson(card));
        message.setCreatedAt(now);
        messageMapper.insert(message);
    }
}
