package com.laker.admin.module.assistant.conversation;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.laker.admin.common.exception.BusinessException;
import com.laker.admin.infrastructure.json.EasyJsonCodec;
import com.laker.admin.module.assistant.agent.AgentContext;
import com.laker.admin.module.assistant.agent.AgentListener;
import com.laker.admin.module.assistant.agent.AssistantAgent;
import com.laker.admin.module.assistant.agent.LlmClient;
import com.laker.admin.module.assistant.agent.PromptBuilder;
import com.laker.admin.module.assistant.conversation.mapper.AiConversationMapper;
import com.laker.admin.module.assistant.conversation.mapper.AiMessageMapper;
import com.laker.admin.module.assistant.dto.ActionDecisionRequest;
import com.laker.admin.module.assistant.dto.ChatRequest;
import com.laker.admin.module.assistant.dto.ChatResponse;
import com.laker.admin.module.assistant.hitl.ActionDecisionService;
import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.tool.ToolSpec;
import com.laker.admin.module.workflow.leave.dto.LeaveRequestView;
import com.laker.admin.module.workflow.leave.service.ILeaveRequestService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/**
 * 场景走查（对应 docs/assistant.md 第 8.6 节）：除模型按脚本回复、请假服务 Mock 外，全部走真实代码
 * （Prompt 组装、Agent Loop、帮助文档检索、请假天数计算、状态存储、确认接口）。
 *
 * <p>运行后在 {@code target/assistant-scenarios.md} 输出每轮发给模型的完整消息、模型回复、接口返回和数据库状态。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Transactional
@TestMethodOrder(MethodOrderer.MethodName.class)
class AssistantScenarioWalkthroughTest {
    private static final long USER_ID = 202604280101000001L;
    /** 2026-07-08 星期三 10:30 */
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 7, 8, 10, 30, 0, 0, ZoneId.of("Asia/Shanghai"));
    private static final StringBuilder LOG = new StringBuilder();

    @Autowired
    private AssistantAgent agent;
    @Autowired
    private ActionDecisionService decisions;
    @Autowired
    private AiConversationMapper conversationMapper;
    @Autowired
    private AiMessageMapper messageMapper;
    @Autowired
    private EasyJsonCodec json;
    @MockitoBean
    private LlmClient llm;
    @MockitoBean
    private ILeaveRequestService leaveService;

    private final Deque<LlmClient.Reply> script = new ArrayDeque<>();
    private int call;
    private long lastMessageId;

    @BeforeEach
    void setUp() {
        when(llm.chat(anyList(), anyList(), any())).thenAnswer(inv -> model(inv.getArgument(0), inv.getArgument(1)));
        LeaveRequestView view = new LeaveRequestView();
        view.setRequestNo("QJ202607080001");
        when(leaveService.apply(any())).thenReturn(view);
    }

    @AfterAll
    static void writeLog() throws IOException {
        Path out = Path.of("target", "assistant-scenarios.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, LOG.toString());
    }

    @Test
    void s1SimpleRag() {
        title("S1 简单 RAG：查帮助文档");
        model(tool("help_doc_search", "{\"query\":\"请假 审批 流程\",\"topK\":null}"));
        model(text("提交后依次经过：部门审批 → 超过 3 天追加总经办复核 → 行政备案。\n\n来源：《请假申请》"));
        ChatResponse r = chat(null, "请假审批流程是怎样的？");
        assertThat(r.status()).isEqualTo("ANSWERED");
    }

    @Test
    void s2SimpleLeaveConfirm() {
        title("S2 简单请假：参数一次给全 → 确认");
        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T18:00:00\",\"reason\":\"回老家\"}"));
        ChatResponse r = chat(null, "帮我请明天一天年假，回老家");
        assertThat(r.status()).isEqualTo("NEED_CONFIRM");

        ChatResponse done = decide(r, r.action().id(), ActionDecisionRequest.Decision.CONFIRM, null);
        assertThat(done.reply()).contains("QJ202607080001");
        verify(leaveService).apply(any());
    }

    @Test
    void s3MultiTurnFollowUp() {
        title("S3 多轮对话：追问依赖上文");
        model(tool("help_doc_search", "{\"query\":\"请假 天数 计算\",\"topK\":null}"));
        model(text("系统按半天计算：09:00 到 18:00 算 1 天，09:00 到 12:00 算 0.5 天，跨天时每天按 2 个半天累计。\n\n来源：《请假申请》"));
        ChatResponse r1 = chat(null, "请假天数怎么算？");

        model(tool("help_doc_search", "{\"query\":\"请假 撤回\",\"topK\":null}"));
        model(text("可以。流程结束前，在“我的流程”的“我发起”列表打开申请，点击“撤回流程”。\n\n来源：《请假申请》"));
        chat(r1.conversationId(), "提交以后还能撤回吗？");

        model(text("算 0.5 天：上午 09:00 到 12:00 按半天计算。"));
        ChatResponse r3 = chat(r1.conversationId(), "那只请一个上午算几天？");
        assertThat(r3.status()).isEqualTo("ANSWERED");
    }

    @Test
    void s4aWriteNeedInputThenSupplyThenConfirm() {
        title("S4a 补参数（写 Tool）：点选 + 打字补充 → 确认");
        model(tool("leave_apply", "{\"leaveType\":null,\"startTime\":null,\"endTime\":null,\"reason\":null}"));
        ChatResponse r1 = chat(null, "我想请个假");
        assertThat(r1.status()).isEqualTo("NEED_INPUT");

        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":null,\"endTime\":null,\"reason\":null}"));
        ChatResponse r2 = chat(r1.conversationId(), "请假类型：年假");
        assertThat(r2.status()).isEqualTo("NEED_INPUT");

        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-10T18:00:00\",\"reason\":\"回老家\"}"));
        ChatResponse r3 = chat(r1.conversationId(), "明天和后天，回老家");
        assertThat(r3.status()).isEqualTo("NEED_CONFIRM");

        decide(r3, r3.action().id(), ActionDecisionRequest.Decision.CONFIRM, null);
    }

    @Test
    void s4bReadNeedInput() {
        title("S4b 补参数（读 Tool）：缺检索词 → 补充 → 执行，卡片清除");
        model(tool("help_doc_search", "{\"query\":null,\"topK\":null}"));
        ChatResponse r1 = chat(null, "帮我查一下");
        assertThat(r1.action().write()).isFalse();
        assertThatThrownBy(() -> decide(r1, r1.action().id(), ActionDecisionRequest.Decision.CONFIRM, null))
                .isInstanceOf(BusinessException.class);

        model(tool("help_doc_search", "{\"query\":\"审批 进度\",\"topK\":null}"));
        model(text("进入“我的流程”，在“我发起”分区可以看到当前节点和流转记录。\n\n来源：《请假申请》"));
        ChatResponse r2 = chat(r1.conversationId(), "审批进度");
        assertThat(r2.activeActionId()).isNull();
    }

    @Test
    void s4cModifyDraft() {
        title("S4c 修改草稿：新草稿替换旧草稿，旧卡片失效");
        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T18:00:00\",\"reason\":\"回老家\"}"));
        ChatResponse r1 = chat(null, "明天请一天年假，回老家");

        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-10T09:00:00\","
                + "\"endTime\":\"2026-07-10T18:00:00\",\"reason\":\"回老家\"}"));
        ChatResponse r2 = chat(r1.conversationId(), "改成后天");
        assertThat(r2.activeActionId()).isNotEqualTo(r1.action().id());

        assertThatThrownBy(() -> decide(r1, r1.action().id(), ActionDecisionRequest.Decision.CONFIRM, null))
                .isInstanceOf(BusinessException.class);
        decide(r2, r2.action().id(), ActionDecisionRequest.Decision.CONFIRM, null);
    }

    @Test
    void s4dCancelWithReason() {
        title("S4d 取消（带理由）");
        model(tool("leave_apply", "{\"leaveType\":\"SICK\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T12:00:00\",\"reason\":\"看病\"}"));
        ChatResponse r1 = chat(null, "明天上午请病假去看病");

        decide(r1, r1.action().id(), ActionDecisionRequest.Decision.CANCEL, "改约到周末了");
        verify(leaveService, never()).apply(any());
    }

    @Test
    void s4eAsideAndTypedConfirm() {
        title("S4e 草稿未处理时插问、在对话框里打“确认”");
        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T18:00:00\",\"reason\":\"回老家\"}"));
        ChatResponse r1 = chat(null, "明天请一天年假，回老家");

        model(tool("help_doc_search", "{\"query\":\"审批 进度 查看\",\"topK\":null}"));
        model(text("提交后进入“我的流程”的“我发起”分区查看进度。上面的年假草稿还没提交，核对后请点击“确认”。\n\n来源：《请假申请》"));
        ChatResponse r2 = chat(r1.conversationId(), "提交以后在哪看进度？");
        assertThat(r2.activeActionId()).isEqualTo(r1.action().id());

        model(text("请点击上方草稿卡片上的“确认”按钮提交，我不能替你确认。"));
        ChatResponse r3 = chat(r1.conversationId(), "确认");
        assertThat(r3.activeActionId()).isEqualTo(r1.action().id());

        decide(r1, r1.action().id(), ActionDecisionRequest.Decision.CONFIRM, null);
    }

    @Test
    void s4fChoice() {
        title("S4f 选择题：意图有歧义 → 用户回“第二个”");
        model(tool("ask_user_choice", "{\"question\":\"你想了解哪一项？\","
                + "\"options\":[\"请假天数怎么计算\",\"请假审批流程\"],\"multiple\":null}"));
        ChatResponse r1 = chat(null, "请假怎么算？");
        assertThat(r1.status()).isEqualTo("NEED_CHOICE");

        model(tool("help_doc_search", "{\"query\":\"请假 审批 流程\",\"topK\":null}"));
        model(text("提交后依次经过：部门审批 → 超过 3 天追加总经办复核 → 行政备案。\n\n来源：《请假申请》"));
        chat(r1.conversationId(), "第二个");
    }

    @Test
    void s4gExpired() {
        title("S4g 草稿过期：30 分钟后再点确认");
        model(tool("leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-09T09:00:00\","
                + "\"endTime\":\"2026-07-09T18:00:00\",\"reason\":\"回老家\"}"));
        ChatResponse r1 = chat(null, "明天请一天年假，回老家");

        ZonedDateTime later = NOW.plusMinutes(31);
        LOG.append("\n**31 分钟后点“确认”**\n\n");
        assertThatThrownBy(() -> decisions.decide(new ActionDecisionRequest(r1.conversationId(), r1.action().id(),
                ActionDecisionRequest.Decision.CONFIRM, null), new AgentContext(USER_ID, "admin", later)))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> LOG.append("```text\nBusinessException: ").append(e.getMessage()).append("\n```\n"));
    }

    @Test
    void s5aReadAndWriteInOneMessage() {
        title("S5a 复杂多需求：一句话里既问规则又要请假（规则和草稿都在回复里）");
        // 并行调用：一次回复里同时要求检索和起草
        model(LlmClient.Reply.call(
                new LlmClient.ToolCall("call_1", "help_doc_search", "{\"query\":\"年假 天数 计算\",\"topK\":null}"),
                new LlmClient.ToolCall("call_2", "leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-13T09:00:00\","
                        + "\"endTime\":\"2026-07-15T18:00:00\",\"reason\":\"回老家\"}")));
        model(text("请假按半天计算：09:00 到 18:00 算 1 天，跨天时每天按 2 个半天累计，下周一到周三共 3 天。\n\n来源：《请假申请》"));
        ChatResponse r1 = chat(null, "年假怎么算？顺便帮我请下周一到周三的年假，回老家");
        assertThat(r1.status()).isEqualTo("NEED_CONFIRM");
        assertThat(r1.reply()).as("模型总结查到的规则 + 系统固定提示").contains("半天计算", "3 天").endsWith("确认前不会提交。");
    }

    @Test
    void s5bTwoWritesInOneMessage() {
        title("S5b 复杂多需求：一句话要办两件写操作（一次只出一张卡，第二件由系统提示稍后再办）");
        // 并行调用两个写操作：第一个出卡，第二个在 prepare 前跳过；没有查询结果，不再调模型，由系统固定提示
        model(LlmClient.Reply.call(
                new LlmClient.ToolCall("call_1", "leave_apply", "{\"leaveType\":\"ANNUAL\",\"startTime\":\"2026-07-13T09:00:00\","
                        + "\"endTime\":\"2026-07-13T18:00:00\",\"reason\":\"回老家\"}"),
                new LlmClient.ToolCall("call_2", "leave_apply", "{\"leaveType\":\"SICK\",\"startTime\":\"2026-07-17T09:00:00\","
                        + "\"endTime\":\"2026-07-17T18:00:00\",\"reason\":\"复诊\"}")));
        ChatResponse r1 = chat(null, "帮我请两段假：下周一年假回老家，下周五病假去复诊");
        assertThat(r1.action().args()).containsEntry("leaveType", "ANNUAL");
        assertThat(r1.reply()).contains("另有 1 项本轮未办理");

        decide(r1, r1.action().id(), ActionDecisionRequest.Decision.CONFIRM, null);

        model(tool("leave_apply", "{\"leaveType\":\"SICK\",\"startTime\":\"2026-07-17T09:00:00\","
                + "\"endTime\":\"2026-07-17T18:00:00\",\"reason\":\"复诊\"}"));
        ChatResponse r2 = chat(r1.conversationId(), "好，继续办周五的病假");
        assertThat(r2.action().args()).containsEntry("leaveType", "SICK");
    }

    // ---------------------------------------------------------------- helpers

    private void model(LlmClient.Reply reply) {
        script.add(reply);
    }

    private static LlmClient.Reply tool(String name, String arguments) {
        return LlmClient.Reply.call(new LlmClient.ToolCall("call_" + name, name, arguments));
    }

    private static LlmClient.Reply text(String text) {
        return LlmClient.Reply.text(text);
    }

    private LlmClient.Reply model(List<Message> messages, List<ToolSpec> tools) {
        call++;
        LOG.append("\n模型调用 #").append(call).append("（tools：")
                .append(tools.isEmpty() ? "无" : tools.stream().map(ToolSpec::name).collect(Collectors.joining(", ")))
                .append("）\n\n```text\n");
        for (Message m : messages) {
            LOG.append(render(m)).append('\n');
        }
        if (script.isEmpty()) {
            LOG.append("```\n\n模型返回：抛出异常（模拟超时）\n");
            throw new IllegalStateException("模型超时");
        }
        LlmClient.Reply reply = script.removeFirst();
        LOG.append("```\n\n模型返回：\n\n```text\n");
        if (!reply.text().isEmpty()) {
            LOG.append(reply.text()).append('\n');
        }
        reply.toolCalls().forEach(c -> LOG.append("tool_call ").append(c.id()).append(' ').append(c.name()).append(' ')
                .append(c.arguments()).append('\n'));
        LOG.append("```\n");
        return reply;
    }

    private String render(Message m) {
        return switch (m.getMessageType()) {
            case SYSTEM -> m.getText().equals(PromptBuilder.SYSTEM_PROMPT) ? "system     SYSTEM_PROMPT（4.1 原文）"
                    : "system     " + m.getText().replace("\n", "\n           ");
            case USER -> "user       " + m.getText();
            case ASSISTANT -> {
                AssistantMessage a = (AssistantMessage) m;
                String calls = a.getToolCalls().stream().map(c -> "tool_call " + c.id() + " " + c.name() + " " + c.arguments())
                        .collect(Collectors.joining("\n           "));
                yield "assistant  " + (calls.isEmpty() ? m.getText().replace("\n", "\n           ") : calls);
            }
            case TOOL -> ((ToolResponseMessage) m).getResponses().stream()
                    .map(r -> "tool       [" + r.id() + "] " + r.responseData())
                    .collect(Collectors.joining("\n"));
        };
    }

    private void title(String title) {
        LOG.append("\n\n## ").append(title).append('\n');
        call = 0;
    }

    private ChatResponse chat(Long conversationId, String message) {
        LOG.append("\n### POST /chat：").append(message).append('\n');
        ChatResponse response = agent.chat(new ChatRequest(message, conversationId),
                new AgentContext(USER_ID, "admin", NOW), AgentListener.NOOP);
        assertThat(script).as("脚本回复应恰好用完").isEmpty();
        logResponse(response);
        return response;
    }

    private ChatResponse decide(ChatResponse turn, String actionId, ActionDecisionRequest.Decision decision, String reason) {
        LOG.append("\n### POST /actions/decide：").append(decision).append(reason == null ? "" : "，理由：" + reason)
                .append("（actionId=").append(shortId(actionId)).append("）\n");
        try {
            ChatResponse response = decisions.decide(new ActionDecisionRequest(turn.conversationId(), actionId, decision, reason),
                    new AgentContext(USER_ID, "admin", NOW));
            logResponse(response);
            return response;
        } catch (BusinessException e) {
            LOG.append("\n```text\nBusinessException: ").append(e.getMessage()).append("\n```\n");
            throw e;
        }
    }

    private void logResponse(ChatResponse r) {
        LOG.append("\n返回：\n\n```text\nstatus=").append(r.status()).append("  activeActionId=").append(shortId(r.activeActionId()))
                .append("\nreply=").append(r.reply().replace("\n", "\\n"));
        PendingAction a = r.action();
        if (a != null) {
            LOG.append("\naction.id=").append(shortId(a.id())).append(" tool=").append(a.tool()).append(" write=").append(a.write())
                    .append("\naction.args=").append(json.toJson(a.args()))
                    .append("\naction.missing=").append(a.missing().stream().map(PendingAction.Input::name).toList())
                    .append("\naction.fields=").append(a.fields().stream().map(f -> f.label() + "=" + f.value()).toList());
        }
        if (r.choice() != null) {
            LOG.append("\nchoice=").append(json.toJson(r.choice()));
        }
        LOG.append("\n```\n");
        AiConversation c = conversationMapper.selectById(r.conversationId());
        LOG.append("\n数据库：\n\n```text\nai_conversation.pending_action_id=").append(shortId(c.getPendingActionId())).append('\n');
        messageMapper.selectList(Wrappers.<AiMessage>lambdaQuery().eq(AiMessage::getConversationId, r.conversationId())
                        .gt(AiMessage::getId, lastMessageId).orderByAsc(AiMessage::getId))
                .forEach(m -> {
                    lastMessageId = Math.max(lastMessageId, m.getId());
                    LOG.append("+ ai_message ").append(m.getRole()).append(" status=").append(m.getStatus())
                            .append(" card=").append(m.getCardJson() == null ? "null" : "有")
                            .append(" content=").append(m.getContent().replace("\n", "\\n")).append('\n');
                });
        LOG.append("```\n");
    }

    private static String shortId(String id) {
        return id == null ? "null" : id.substring(0, 6) + "…";
    }
}
