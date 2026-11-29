package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiResponsesLlmClientTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final OpenAiResponsesLlmClient client = new OpenAiResponsesLlmClient(new AssistantProperties(), mapper);

    @Test
    void mapsMessagesToResponsesInputItems() {
        List<Map<String, Object>> input = OpenAiResponsesLlmClient.input(List.of(
                new SystemMessage("规则"),
                new UserMessage("帮我查请假流程"),
                AssistantMessage.builder().content("")
                        .toolCalls(List.of(new AssistantMessage.ToolCall("call_1", "function", "help_doc_search", "{\"query\":\"请假\"}")))
                        .build(),
                ToolResponseMessage.builder()
                        .responses(List.of(new ToolResponseMessage.ToolResponse("call_1", "help_doc_search", "{\"ok\":true}")))
                        .build()));

        assertThat(input).containsExactly(
                Map.of("role", "developer", "content", "规则"),
                Map.of("role", "user", "content", "帮我查请假流程"),
                Map.of("type", "function_call", "call_id", "call_1", "name", "help_doc_search", "arguments", "{\"query\":\"请假\"}"),
                Map.of("type", "function_call_output", "call_id", "call_1", "output", "{\"ok\":true}"));
    }

    @Test
    void replaysRawOutputIncludingReasoningWithToolResults() throws Exception {
        LlmClient.Reply reply = client.parse(mapper.readTree("""
                {"output":[
                  {"type":"reasoning","id":"rs_1","summary":[],"encrypted_content":"gAAA"},
                  {"type":"function_call","id":"fc_1","call_id":"call_1","name":"echo","arguments":"{}"}]}
                """));
        AssistantMessage assistant = AssistantMessage.builder().content(reply.text())
                .toolCalls(List.of(new AssistantMessage.ToolCall("call_1", "function", "echo", "{}")))
                .properties(Map.of(AgentLoop.RAW_OUTPUT, reply.rawOutput()))
                .build();

        List<Map<String, Object>> input = OpenAiResponsesLlmClient.input(List.of(new UserMessage("hi"), assistant));

        assertThat(input).hasSize(3);
        assertThat(input.get(1)).containsEntry("type", "reasoning").containsEntry("encrypted_content", "gAAA");
        assertThat(input.get(2)).containsEntry("type", "function_call").containsEntry("call_id", "call_1");
        AssistantProperties reasoning = new AssistantProperties();
        reasoning.getModel().setReasoningEffort("low");
        assertThat(new OpenAiResponsesLlmClient(reasoning, mapper).request(List.of(), List.of(), false))
                .as("开启推理时才要加密推理条目").containsEntry("include", List.of("reasoning.encrypted_content"));
    }

    @Test
    void requestSendsToolsOnlyWhenPresent() {
        ToolSpec spec = new ToolSpec("echo", "回声", "返回 query",
                List.of(ToolSpec.Param.required("query", "检索词", "string", "")));

        Map<String, Object> withTools = client.request(List.of(new UserMessage("hi")), List.of(spec), true);
        assertThat(withTools).containsEntry("model", "gpt-6-luna")
                .containsEntry("reasoning", Map.of("effort", "none")).doesNotContainKey("include")
                .containsEntry("store", false)
                .containsEntry("max_output_tokens", 4000).doesNotContainKey("temperature");
        assertThat((List<?>) withTools.get("tools")).singleElement()
                .satisfies(t -> assertThat(((Map<?, ?>) t).get("name")).isEqualTo("echo"));

        Map<String, Object> noTools = client.request(List.of(new UserMessage("hi")), List.of(), false);
        assertThat(noTools).doesNotContainKey("tools");

        AssistantProperties plain = new AssistantProperties();
        plain.getModel().setReasoningEffort("");
        assertThat(new OpenAiResponsesLlmClient(plain, mapper).request(List.of(), List.of(), false))
                .as("普通模型：不发任何推理参数").doesNotContainKeys("reasoning", "include");
    }

    @Test
    void aggregatesStreamDeltasAndReadsToolCallsFromCompletedResponse() {
        List<String> deltas = new ArrayList<>();
        LlmClient.Reply reply = client.aggregate(List.of(
                "{\"type\":\"response.created\"}",
                "{\"type\":\"response.output_text.delta\",\"delta\":\"好\"}",
                "{\"type\":\"response.output_text.delta\",\"delta\":\"的\"}",
                "{\"type\":\"response.completed\",\"response\":{\"output\":["
                        + "{\"type\":\"reasoning\"},"
                        + "{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"好的\"}]},"
                        + "{\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"echo\",\"arguments\":\"{\\\"query\\\":\\\"x\\\"}\"}]}}"),
                deltas::add);

        assertThat(deltas).containsExactly("好", "的");
        assertThat(reply.text()).isEqualTo("好的");
        assertThat(reply.toolCalls()).containsExactly(new LlmClient.ToolCall("call_1", "echo", "{\"query\":\"x\"}"));
    }

    @Test
    void throwsOnErrorEventOrTruncatedStream() {
        assertThatThrownBy(() -> client.aggregate(List.of("{\"type\":\"error\",\"message\":\"rate limited\"}"), d -> {
        })).hasMessageContaining("rate limited");
        assertThatThrownBy(() -> client.aggregate(List.of("{\"type\":\"response.output_text.delta\",\"delta\":\"x\"}"), d -> {
        })).hasMessageContaining("意外结束");
    }
}
