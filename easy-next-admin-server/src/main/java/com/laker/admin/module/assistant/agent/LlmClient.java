package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.springframework.ai.chat.messages.Message;

import java.util.List;
import java.util.function.Consumer;

/**
 * 大模型端口：发消息数组 + 可用 Tool，拿回文本或 tool_calls。
 * 两个实现：{@link OpenAiResponsesLlmClient}（默认）和 {@link OpenAiChatCompletionsLlmClient}；测试里用假实现即可驱动整个 Agent Loop。
 */
public interface LlmClient {

    /**
     * @param tools   本次允许模型调用的 Tool；空列表表示不给 Tool，模型只能输出文本
     * @param onDelta 流式文本回调
     */
    Reply chat(List<Message> messages, List<ToolSpec> tools, Consumer<String> onDelta);

    /**
     * 模型的一次回复：要么有 text（直接回答），要么有 toolCalls（要求调用 Tool），也可能都有。
     *
     * @param rawOutput Responses API 的原始 output 条目（含加密推理），下一次请求原样回传；Chat Completions 为空
     */
    record Reply(String text, List<ToolCall> toolCalls, List<JsonNode> rawOutput) {
        public Reply {
            text = text == null ? "" : text;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            rawOutput = rawOutput == null ? List.of() : List.copyOf(rawOutput);
        }

        public Reply(String text, List<ToolCall> toolCalls) {
            this(text, toolCalls, List.of());
        }

        public static Reply text(String text) {
            return new Reply(text, List.of());
        }

        public static Reply call(ToolCall... calls) {
            return new Reply("", List.of(calls));
        }
    }

    /** @param arguments 模型给出的原始 JSON 字符串，例如 {@code {"query":"请假流程"}} */
    record ToolCall(String id, String name, String arguments) {
    }
}
