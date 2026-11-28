package com.laker.admin.module.assistant.conversation;

import com.laker.admin.common.exception.BusinessException;
import com.laker.admin.module.assistant.agent.AgentContext;
import com.laker.admin.module.assistant.agent.AgentListener;
import com.laker.admin.module.assistant.agent.AssistantAgent;
import com.laker.admin.module.assistant.agent.LlmClient;
import com.laker.admin.module.assistant.dto.ActionDecisionRequest;
import com.laker.admin.module.assistant.dto.ChatRequest;
import com.laker.admin.module.assistant.dto.ChatResponse;
import com.laker.admin.module.assistant.dto.MessageView;
import com.laker.admin.module.assistant.hitl.ActionDecisionService;
import com.laker.admin.module.workflow.leave.dto.LeaveRequestView;
import com.laker.admin.module.workflow.leave.service.ILeaveRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 端到端：补参数 → 确认卡片 → 确认/取消，模型和请假服务用 Mock，其余走真实 Spring + H2。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Transactional
class AssistantHumanInTheLoopIntegrationTest {
    private static final long USER_ID = 202604280101000001L;

    @Autowired
    private AssistantAgent agent;
    @Autowired
    private ActionDecisionService decisionService;
    @Autowired
    private ConversationService conversations;
    @MockitoBean
    private LlmClient llm;
    @MockitoBean
    private ILeaveRequestService leaveRequestService;

    @BeforeEach
    void stubLeaveService() {
        LeaveRequestView view = new LeaveRequestView();
        view.setRequestNo("QJ-TEST-001");
        when(leaveRequestService.apply(any())).thenReturn(view);
    }

    @Test
    void needInputThenConfirmThenCommitOnce() {
        modelCalls("leave_apply", "{\"leaveType\":\"ANNUAL\"}");
        ChatResponse first = chat(null, "帮我请年假");
        assertThat(first.status()).isEqualTo("NEED_INPUT");
        assertThat(first.action().missing()).extracting(m -> m.name()).containsExactly("startTime", "endTime", "reason");

        modelCalls("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T18:00:00\",\"reason\":\"回老家\"}");
        ChatResponse second = chat(first.conversationId(), "明天全天，回老家");
        assertThat(second.status()).isEqualTo("NEED_CONFIRM");
        assertThat(second.activeActionId()).isEqualTo(second.action().id());
        assertThat(second.action().args()).as("给模型看的参数与 Schema 同形").doesNotContainKey("days");
        assertThat(second.action().commitArgs()).containsKey("days");

        when(llm.chat(anyList(), anyList(), any())).thenReturn(LlmClient.Reply.text("年假按工作日计算"));
        ChatResponse aside = chat(first.conversationId(), "年假怎么算");
        assertThat(aside.activeActionId()).as("插问别的问题，草稿保留").isEqualTo(second.action().id());

        assertThatThrownBy(() -> decide(second, first.action().id(), ActionDecisionRequest.Decision.CONFIRM))
                .as("旧卡片不能确认").isInstanceOf(BusinessException.class);

        ChatResponse confirmed = decide(second, second.action().id(), ActionDecisionRequest.Decision.CONFIRM);
        assertThat(confirmed.reply()).contains("QJ-TEST-001");
        verify(leaveRequestService).apply(any());

        assertThatThrownBy(() -> decide(second, second.action().id(), ActionDecisionRequest.Decision.CONFIRM))
                .as("重复确认").isInstanceOf(BusinessException.class);

        List<MessageView> messages = conversations.messages(first.conversationId(), USER_ID);
        assertThat(confirmed.activeActionId()).isNull();
        assertThat(messages).extracting(MessageView::role)
                .containsExactly("USER", "ASSISTANT", "USER", "ASSISTANT", "USER", "ASSISTANT", "USER", "ASSISTANT");
        assertThat(messages).noneMatch(MessageView::actionActive);
    }

    @Test
    void cancelDoesNotWrite() {
        modelCalls("leave_apply", "{\"leaveType\":\"SICK\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T12:00:00\",\"reason\":\"看病\"}");
        ChatResponse draft = chat(null, "明天上午请病假看病");
        assertThat(conversations.messages(draft.conversationId(), USER_ID).get(1).actionActive()).isTrue();

        ChatResponse cancelled = decide(draft, draft.action().id(), ActionDecisionRequest.Decision.CANCEL);

        assertThat(cancelled.reply()).startsWith("已取消");
        verifyNoInteractions(leaveRequestService);
    }

    @Test
    void readToolAsksForRequiredParamThenRunsAndClearsPending() {
        modelCalls("help_doc_search", "{}");
        ChatResponse first = chat(null, "帮我查一下");
        assertThat(first.status()).isEqualTo("NEED_INPUT");
        assertThat(first.action().write()).isFalse();
        assertThat(first.action().missing()).extracting(m -> m.name()).containsExactly("query");
        assertThatThrownBy(() -> decide(first, first.action().id(), ActionDecisionRequest.Decision.CONFIRM))
                .as("读卡片不能确认").isInstanceOf(BusinessException.class);

        when(llm.chat(anyList(), anyList(), any()))
                .thenReturn(LlmClient.Reply.call(new LlmClient.ToolCall("call-1", "help_doc_search", "{\"query\":\"请假\"}")))
                .thenReturn(LlmClient.Reply.text("请假入口在……"));
        ChatResponse second = chat(first.conversationId(), "请假");

        assertThat(second.status()).isEqualTo("ANSWERED");
        assertThat(second.activeActionId()).isNull();
        assertThat(conversations.messages(first.conversationId(), USER_ID)).noneMatch(MessageView::actionActive);
    }

    @Test
    void otherUserCannotSeeConversation() {
        when(llm.chat(anyList(), anyList(), any())).thenReturn(LlmClient.Reply.text("你好"));
        ChatResponse response = chat(null, "你好");

        assertThatThrownBy(() -> conversations.messages(response.conversationId(), 1L))
                .isInstanceOf(BusinessException.class);
    }

    private void modelCalls(String tool, String arguments) {
        when(llm.chat(anyList(), anyList(), any()))
                .thenReturn(LlmClient.Reply.call(new LlmClient.ToolCall("call-1", tool, arguments)));
    }

    private ChatResponse chat(Long conversationId, String message) {
        return agent.chat(new ChatRequest(message, conversationId), context(conversationId), AgentListener.NOOP);
    }

    private ChatResponse decide(ChatResponse turn, String actionId, ActionDecisionRequest.Decision decision) {
        return decisionService.decide(new ActionDecisionRequest(turn.conversationId(), actionId, decision, null),
                context(turn.conversationId()));
    }

    private static AgentContext context(Long conversationId) {
        return new AgentContext(USER_ID, "admin", conversationId, ZonedDateTime.now());
    }
}
