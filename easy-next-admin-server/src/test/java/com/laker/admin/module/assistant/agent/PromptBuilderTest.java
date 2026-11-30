package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laker.admin.infrastructure.json.EasyJsonCodec;
import com.laker.admin.module.assistant.conversation.AiMessage;
import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PromptBuilderTest {
    private final PromptBuilder builder = new PromptBuilder(new EasyJsonCodec(new ObjectMapper()));
    private final AgentContext context = new AgentContext(1L, "张三",
            ZonedDateTime.of(2026, 7, 8, 10, 30, 0, 0, ZoneId.of("Asia/Shanghai")));

    @Test
    void buildsSystemContextHistoryAndUserMessage() {
        List<Message> messages = builder.build(context, null,
                List.of(message(AiMessage.USER, "你好"), message(AiMessage.ASSISTANT, "你好，有什么可以帮你？")),
                "怎么请假");

        assertThat(messages).extracting(Message::getMessageType).containsExactly(
                MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.SYSTEM, MessageType.USER);
        assertThat(messages.get(0).getText()).as("固定规则单独在最前，便于缓存").isEqualTo(PromptBuilder.SYSTEM_PROMPT);
        assertThat(messages.get(3).getText()).as("动态上下文在历史之后、本轮问题之前").startsWith("## 运行上下文\n{").contains(
                "\"now\":\"2026-07-08 10:30\"", "\"weekday\":\"星期三\"", "\"user\":\"张三\"").doesNotContain("pendingAction");
        assertThat(messages.get(4).getText()).isEqualTo("怎么请假");
    }

    @Test
    void systemPromptStaysGenericAndToolRulesLiveInToolSpecs() {
        assertThat(PromptBuilder.SYSTEM_PROMPT).doesNotContain("help_doc_search", "leave_apply", "请假");
    }

    @Test
    void exposesPendingActionArgsAndMissingNames() {
        ToolSpec spec = new ToolSpec("leave_apply", "请假申请", "", List.of(
                ToolSpec.Param.required("leaveType", "请假类型", "string", ""),
                ToolSpec.Param.required("reason", "请假事由", "string", "")));
        PendingAction pending = PendingAction.needInput(spec, true, Map.of("leaveType", "ANNUAL"),
                context.now().toLocalDateTime());

        String contextJson = builder.build(context, pending, List.of(), "回老家").get(1).getText();

        assertThat(contextJson).contains("\"question\":\"「请假申请」还需要补充：请假事由。\"", "\"tool\":\"leave_apply\"",
                "\"args\":{\"leaveType\":\"ANNUAL\"}", "\"missing\":[\"reason\"]");
    }

    @Test
    void replaysChoiceOptionsSoUserCanAnswerByIndex() {
        AiMessage choice = message(AiMessage.ASSISTANT, "你想了解哪一项？");
        choice.setStatus(AgentResult.Status.WAITING.name());
        choice.setCardJson("{\"question\":\"你想了解哪一项？\",\"options\":[\"请假天数怎么计算\",\"请假审批流程\"],\"multiple\":false}");

        List<Message> messages = builder.build(context, null,
                List.of(message(AiMessage.USER, "请假怎么算？"), choice), "第二个");

        assertThat(messages.get(2).getText())
                .isEqualTo("你想了解哪一项？\n选项：1. 请假天数怎么计算；2. 请假审批流程（单选）");
    }

    private static AiMessage message(String role, String content) {
        AiMessage message = new AiMessage();
        message.setRole(role);
        message.setContent(content);
        return message;
    }
}
