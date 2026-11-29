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

class OpenAiChatCompletionsLlmClientTest {
    private final OpenAiChatCompletionsLlmClient client =
            new OpenAiChatCompletionsLlmClient(new AssistantProperties(), new ObjectMapper());

    @Test
    void mapsMessagesToChatCompletionsFormat() {
        List<Map<String, Object>> messages = OpenAiChatCompletionsLlmClient.messages(List.of(
                new SystemMessage("规则"),
                new UserMessage("帮我查请假流程"),
                AssistantMessage.builder().content("")
                        .toolCalls(List.of(new AssistantMessage.ToolCall("call_1", "function", "help_doc_search", "{\"query\":\"请假\"}")))
                        .build(),
                ToolResponseMessage.builder()
                        .responses(List.of(new ToolResponseMessage.ToolResponse("call_1", "help_doc_search", "{\"ok\":true}")))
                        .build()));

        assertThat(messages).containsExactly(
                Map.of("role", "system", "content", "规则"),
                Map.of("role", "user", "content", "帮我查请假流程"),
                Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of("id", "call_1", "type", "function",
                        "function", Map.of("name", "help_doc_search", "arguments", "{\"query\":\"请假\"}")))),
                Map.of("role", "tool", "tool_call_id", "call_1", "content", "{\"ok\":true}"));
    }

    @Test
    void requestUsesChatCompletionsParameterNames() {
        ToolSpec spec = new ToolSpec("echo", "回声", "返回 query",
                List.of(ToolSpec.Param.required("query", "检索词", "string", "")));

        Map<String, Object> body = client.request(List.of(new UserMessage("hi")), List.of(spec), true);
        assertThat(body).containsEntry("reasoning_effort", "none").containsEntry("max_completion_tokens", 4000)
                .containsEntry("stream", true).doesNotContainKeys("temperature", "parallel_tool_calls");
        assertThat((List<?>) body.get("tools")).singleElement()
                .satisfies(t -> assertThat(((Map<?, ?>) ((Map<?, ?>) t).get("function")).get("name")).isEqualTo("echo"));
        assertThat(client.request(List.of(new UserMessage("hi")), List.of(), false)).doesNotContainKey("tools");
    }

    @Test
    void mergesStreamedToolCallFragmentsByIndex() {
        List<String> deltas = new ArrayList<>();
        LlmClient.Reply reply = client.aggregate(List.of(
                "{\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"好\"}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"help_doc_search\",\"arguments\":\"\"}}]}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"query\\\":\"}}]}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"id\":\"call_2\",\"function\":{\"name\":\"leave_apply\",\"arguments\":\"{}\"}}]}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"请假\\\"}\"}}]}}]}",
                "[DONE]"), deltas::add);

        assertThat(deltas).containsExactly("好");
        assertThat(reply.text()).isEqualTo("好");
        assertThat(reply.toolCalls()).containsExactly(
                new LlmClient.ToolCall("call_1", "help_doc_search", "{\"query\":\"请假\"}"),
                new LlmClient.ToolCall("call_2", "leave_apply", "{}"));
    }

    @Test
    void acceptsSeveralToolCallsInOneChunk() {
        LlmClient.Reply reply = client.aggregate(List.of(
                "{\"choices\":[{\"delta\":{\"tool_calls\":["
                        + "{\"index\":0,\"id\":\"a\",\"function\":{\"name\":\"help_doc_search\",\"arguments\":\"{}\"}},"
                        + "{\"index\":1,\"id\":\"b\",\"function\":{\"name\":\"leave_apply\",\"arguments\":\"{}\"}}]}}]}"), d -> {
        });

        assertThat(reply.toolCalls()).extracting(LlmClient.ToolCall::id).containsExactly("a", "b");
    }

    @Test
    void parsesNonStreamingResponseAndErrors() {
        LlmClient.Reply reply = client.parse(client.readTree("{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":["
                + "{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"echo\",\"arguments\":\"{}\"}}]}}]}"));
        assertThat(reply.text()).isEmpty();
        assertThat(reply.toolCalls()).containsExactly(new LlmClient.ToolCall("call_1", "echo", "{}"));

        assertThatThrownBy(() -> client.aggregate(List.of("{\"error\":{\"message\":\"rate limited\"}}"), d -> {
        })).hasMessageContaining("rate limited");
    }
}
