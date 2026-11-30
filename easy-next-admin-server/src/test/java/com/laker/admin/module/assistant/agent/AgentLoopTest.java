package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laker.admin.infrastructure.json.EasyJsonCodec;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.tool.ReadTool;
import com.laker.admin.module.assistant.tool.ToolRegistry;
import com.laker.admin.module.assistant.tool.ToolSpec;
import com.laker.admin.module.assistant.tool.WriteTool;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentLoopTest {
    private static final AgentContext CONTEXT = new AgentContext(1L, "张三", ZonedDateTime.now());

    private final ScriptedLlm llm = new ScriptedLlm();
    private final AgentLoop loop = new AgentLoop(llm, new ToolRegistry(List.of(new EchoReadTool(), new DemoWriteTool())),
            new EasyJsonCodec(new ObjectMapper()), new AssistantProperties());

    @Test
    void answersDirectlyWhenModelReturnsText() {
        llm.reply(LlmClient.Reply.text("你好"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.ANSWERED);
        assertThat(result.reply()).isEqualTo("你好");
        assertThat(llm.toolsSeen.get(0)).extracting(ToolSpec::name)
                .containsExactly("echo", "demo_write", "ask_user_choice");
    }

    @Test
    void feedsReadToolResultBackAndLoops() {
        llm.reply(call("echo", "{\"query\":\"请假\"}"));
        llm.reply(LlmClient.Reply.text("找到了"));

        AgentResult result = run();

        assertThat(result.reply()).isEqualTo("找到了");
        List<Message> second = llm.messagesSeen.get(1);
        ToolResponseMessage tool = (ToolResponseMessage) second.get(second.size() - 1);
        assertThat(tool.getResponses().get(0).responseData()).isEqualTo("{\"ok\":true,\"data\":{\"echo\":\"请假\"}}");
    }

    @Test
    void pausesForInputWhenWriteToolMissesRequiredParams() {
        // strict 模式下模型会传全部参数，不知道的传 null
        llm.reply(call("demo_write", "{\"title\":\"标题\",\"days\":null,\"level\":null,\"remark\":null}"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.action().missing()).containsExactly("days");
        assertThat(result.action().write()).isTrue();
        assertThat(result.action().args()).as("null 视为没给：去掉后再补默认值").containsOnly(
                java.util.Map.entry("title", "标题"), java.util.Map.entry("level", "普通"));
        assertThat(result.reply()).as("没有查询结果：不再调模型，直接用固定提示").contains("天数");
        assertThat(llm.messagesSeen).hasSize(1);
    }

    @Test
    void pausesForConfirmWithFixedNoticeAndNoExtraModelCall() {
        llm.reply(call("demo_write", "{\"title\":\"标题\",\"days\":2}"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.reply()).isEqualTo("已生成「演示写入」草稿，请核对后点击“确认”，确认前不会提交。");
        assertThat(llm.messagesSeen).as("单个动作直接返回卡片，不再调模型").hasSize(1);
        assertThat(result.action().confirmable()).isTrue();
        assertThat(result.action().fields()).extracting(WriteTool.Field::value).containsExactly("标题", "2", "普通");
    }

    @Test
    void pausesForInputWhenReadToolMissesRequiredParams() {
        llm.reply(call("echo", "{}"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.action().write()).isFalse();
        assertThat(result.action().missing()).containsExactly("query");
        assertThat(result.reply()).contains("检索词");
    }

    @Test
    void readResultBeforeCardIsKeptInReply() {
        llm.reply(call("echo", "{\"query\":\"规则\"}"));
        llm.reply(call("demo_write", "{\"title\":\"A\",\"days\":1}"));
        llm.reply(LlmClient.Reply.text("规则是……；草稿已生成，请确认。"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.reply()).as("模型总结 + 固定提示").startsWith("规则是").endsWith("确认前不会提交。");
        assertThat(llm.toolsSeen.get(2)).as("总结不给 Tool").isEmpty();
        assertThat(llm.messagesSeen.get(2)).as("总结时能看到之前的检索结果")
                .anyMatch(m -> m instanceof ToolResponseMessage t && t.getResponses().get(0).responseData().contains("规则"));
    }

    @Test
    void secondWriteIsSkippedBeforePrepareAndNoticeIsFixed() {
        llm.reply(new LlmClient.Reply("", List.of(
                new LlmClient.ToolCall("c1", "demo_write", "{\"title\":\"A\",\"days\":1}"),
                new LlmClient.ToolCall("c2", "demo_write", "{\"title\":\"B\",\"days\":-1}"))));

        AgentResult result = run();

        assertThat(result.action().args()).containsEntry("title", "A");
        assertThat(result.reply()).as("B 的 days 非法却没有报错：prepare 根本没执行，直接记为未办理")
                .contains("另有 1 项本轮未办理（演示写入）");
        assertThat(llm.messagesSeen).hasSize(1);
    }

    @Test
    void readAfterCardStillRunsButChoiceAfterCardDoesNot() {
        llm.reply(new LlmClient.Reply("", List.of(
                new LlmClient.ToolCall("c1", "demo_write", "{\"title\":\"A\",\"days\":1}"),
                new LlmClient.ToolCall("c2", "echo", "{\"query\":\"规则\"}"),
                new LlmClient.ToolCall("c3", "ask_user_choice", "{\"question\":\"哪个？\",\"options\":[\"甲\",\"乙\"],\"multiple\":null}"))));
        llm.reply(LlmClient.Reply.text("规则是……；草稿已生成，请确认。"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        List<String> responses = llm.messagesSeen.get(1).stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(m -> ((ToolResponseMessage) m).getResponses().get(0).responseData()).toList();
        assertThat(responses).hasSize(3);
        assertThat(responses.get(0)).contains("WAITING");
        assertThat(responses.get(1)).as("读没有副作用，卡片之后照常执行").contains("\"echo\":\"规则\"");
        assertThat(responses.get(2)).contains("未执行");
    }

    @Test
    void optionalParamsNeverBlockAndModelValueWinsOverDefault() {
        llm.reply(call("demo_write", "{\"title\":\"标题\",\"days\":1,\"level\":\"紧急\",\"remark\":\"说明\"}"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.action().args()).containsEntry("level", "紧急").containsEntry("remark", "说明");
    }

    @Test
    void returnsPrepareErrorToModelSoItCanFix() {
        llm.reply(call("demo_write", "{\"title\":\"标题\",\"days\":-1}"));
        llm.reply(LlmClient.Reply.text("天数需要大于 0，请重新告诉我"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.ANSWERED);
        assertThat(lastToolResponse()).contains("days 必须大于 0");
    }

    @Test
    void returnsUnknownToolAndBadJsonAsObservations() {
        llm.reply(new LlmClient.Reply("", List.of(
                new LlmClient.ToolCall("c1", "not_exists", "{}"),
                new LlmClient.ToolCall("c2", "echo", "{bad json"))));
        llm.reply(LlmClient.Reply.text("抱歉"));

        run();

        List<Message> second = llm.messagesSeen.get(1);
        assertThat(second.subList(second.size() - 2, second.size()))
                .allMatch(ToolResponseMessage.class::isInstance);
        assertThat(lastToolResponse()).contains("参数不是合法 JSON");
    }

    @Test
    void asksUserChoice() {
        llm.reply(call("ask_user_choice", "{\"question\":\"你指哪个？\",\"options\":[\"请假\",\"报修\"]}"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.action().options()).containsExactly("请假", "报修");
        assertThat(result.action().tool()).as("选择题不属于任何 Tool").isNull();
        assertThat(result.action().confirmable()).isFalse();
        assertThat(result.reply()).isEqualTo("你指哪个？");
    }

    @Test
    void answeringChoiceCanCallAnyTool() {
        PendingAction choice = PendingAction.ask("你指哪个？", List.of("甲", "乙"), false, CONTEXT.now().toLocalDateTime());
        llm.reply(call("demo_write", "{\"title\":\"乙\",\"days\":1}"));

        AgentResult result = loop.run(List.of(new UserMessage("乙")), CONTEXT, choice, AgentListener.NOOP);

        assertThat(result.action().tool()).isEqualTo("demo_write");
        assertThat(result.action().args()).containsEntry("title", "乙");
    }

    @Test
    void choiceNeverReplacesWriteDraft() {
        llm.reply(call("demo_write", "{\"title\":\"A\",\"days\":1}"));
        PendingAction draft = run().action();
        llm.reply(call("ask_user_choice", "{\"question\":\"你指哪个？\",\"options\":[\"甲\",\"乙\"]}"));
        llm.reply(new LlmClient.Reply("你指甲还是乙？", List.of()));

        AgentResult result = loop.run(List.of(new UserMessage("怎么算？")), CONTEXT, draft, AgentListener.NOOP);

        assertThat(result.status()).as("改用文字提问，草稿保留").isEqualTo(AgentResult.Status.ANSWERED);
        assertThat(result.action()).isNull();
    }

    @Test
    void writeAfterChoiceIsSkipped() {
        llm.reply(new LlmClient.Reply("", List.of(
                new LlmClient.ToolCall("c1", "ask_user_choice", "{\"question\":\"哪个？\",\"options\":[\"甲\",\"乙\"]}"),
                new LlmClient.ToolCall("c2", "demo_write", "{\"title\":\"A\",\"days\":1}"))));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.WAITING);
        assertThat(result.action().options()).as("选择题先出卡，之后的写调用不执行").containsExactly("甲", "乙");
        assertThat(result.reply()).contains("另有 1 项本轮未办理（演示写入）");
        assertThat(llm.messagesSeen).hasSize(1);
    }

    @Test
    void returnsInvalidChoiceToModelInsteadOfShowingEmptyCard() {
        llm.reply(call("ask_user_choice", "{\"question\":\"你指哪个？\",\"options\":[\"请假\"],\"multiple\":null}"));
        llm.reply(LlmClient.Reply.text("你是想请假吗？"));

        AgentResult result = run();

        assertThat(result.status()).isEqualTo(AgentResult.Status.ANSWERED);
        assertThat(lastToolResponse()).contains("options 需要 2-6 个");
    }

    @Test
    void lastStepHasNoToolsAndFallsBackWhenStillCalling() {
        for (int i = 0; i < 5; i++) {
            llm.reply(call("echo", "{\"query\":\"x\"}"));
        }

        AgentResult result = run();

        assertThat(llm.toolsSeen).hasSize(5);
        assertThat(llm.toolsSeen.get(4)).isEmpty();
        assertThat(result.reply()).contains("限定步数");
    }

    @Test
    void stopsWhenUserCancelled() {
        AgentListener cancelled = new AgentListener() {
            public void progress(String text) {
            }

            public void delta(String text) {
            }

            public boolean cancelled() {
                return true;
            }
        };

        assertThatThrownBy(() -> loop.run(List.of(new UserMessage("hi")), CONTEXT, cancelled))
                .isInstanceOf(CancellationException.class);
    }

    private AgentResult run() {
        return loop.run(List.of(new UserMessage("hi")), CONTEXT, AgentListener.NOOP);
    }

    private String lastToolResponse() {
        List<Message> last = llm.messagesSeen.get(llm.messagesSeen.size() - 1);
        ToolResponseMessage tool = (ToolResponseMessage) last.get(last.size() - 1);
        return tool.getResponses().get(0).responseData();
    }

    private static LlmClient.Reply call(String name, String arguments) {
        return LlmClient.Reply.call(new LlmClient.ToolCall("call-" + name, name, arguments));
    }

    /** 按顺序返回预设回复，并记录每次收到的消息和 Tool。 */
    static class ScriptedLlm implements LlmClient {
        final Deque<Reply> replies = new ArrayDeque<>();
        final List<List<Message>> messagesSeen = new ArrayList<>();
        final List<List<ToolSpec>> toolsSeen = new ArrayList<>();

        void reply(Reply reply) {
            replies.add(reply);
        }

        @Override
        public Reply chat(List<Message> messages, List<ToolSpec> tools, Consumer<String> onDelta) {
            messagesSeen.add(List.copyOf(messages));
            toolsSeen.add(tools);
            return replies.removeFirst();
        }
    }

    static class EchoReadTool implements ReadTool {
        public ToolSpec spec() {
            return new ToolSpec("echo", "回声", "返回 query",
                    List.of(ToolSpec.Param.required("query", "检索词", "string", "")));
        }

        public Object execute(Map<String, Object> args, AgentContext context) {
            return Map.of("echo", args.get("query"));
        }
    }

    static class DemoWriteTool implements WriteTool {
        public ToolSpec spec() {
            return new ToolSpec("demo_write", "演示写入", "", List.of(
                    ToolSpec.Param.required("title", "标题", "string", ""),
                    ToolSpec.Param.required("days", "天数", "integer", ""),
                    ToolSpec.Param.optional("level", "级别", "string", "").withDefault("普通"),
                    ToolSpec.Param.optional("remark", "备注", "string", "")));
        }

        public List<Field> prepare(Map<String, Object> args, AgentContext context) {
            if (((Number) args.get("days")).intValue() <= 0) {
                throw new IllegalArgumentException("days 必须大于 0");
            }
            return List.of(new Field("标题", String.valueOf(args.get("title"))),
                    new Field("天数", String.valueOf(args.get("days"))),
                    new Field("级别", String.valueOf(args.get("level"))));
        }

        public String commit(Map<String, Object> args, AgentContext context) {
            return "ok";
        }
    }
}
