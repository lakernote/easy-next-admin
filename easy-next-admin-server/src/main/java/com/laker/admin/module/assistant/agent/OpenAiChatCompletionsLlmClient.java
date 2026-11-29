package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * OpenAI Chat Completions（{@code POST /v1/chat/completions}）客户端，{@code easy.assistant.model.api=chat-completions} 时启用，
 * 适合各类 OpenAI 兼容网关和本地模型（vLLM、Ollama 等）。
 *
 * <pre>
 * 消息数组 → messages：
 *   system                 → {"role":"system","content":...}
 *   user / assistant 文本  → {"role":"user|assistant","content":...}
 *   assistant 的 tool_call → {"role":"assistant","tool_calls":[{"id","type":"function","function":{"name","arguments"}}]}
 *   tool 结果              → {"role":"tool","tool_call_id","content"}
 * tools → {"type":"function","function":{"name","description","parameters","strict"}}
 * 返回 choices[0].message：content → 文本；tool_calls → ToolCall
 * 流式返回 choices[0].delta 分片：content 逐段拼接；tool_calls 按 index 归并（见 aggregate）
 * </pre>
 */
@Component
@ConditionalOnProperty(prefix = "easy.assistant.model", name = "api", havingValue = "chat-completions")
public class OpenAiChatCompletionsLlmClient extends OpenAiHttpLlmClient {

    public OpenAiChatCompletionsLlmClient(AssistantProperties properties, ObjectMapper mapper) {
        super(properties, mapper, properties.getModel().getCompletionsPath());
    }

    @Override
    Map<String, Object> request(List<Message> messages, List<ToolSpec> tools, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", properties.getModel());
        body.put("messages", messages(messages));
        if (!tools.isEmpty()) {
            // OpenAI 不接受空的 tools 数组
            body.put("tools", tools.stream().map(this::functionTool).toList());
        }
        if (hasText(properties.getReasoningEffort())) {
            body.put("reasoning_effort", properties.getReasoningEffort());
        }
        if (properties.getTemperature() != null) {
            body.put("temperature", properties.getTemperature());
        }
        if (properties.getMaxCompletionTokens() != null) {
            body.put("max_completion_tokens", properties.getMaxCompletionTokens());
        }
        body.put("stream", stream);
        return body;
    }

    static List<Map<String, Object>> messages(List<Message> messages) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Message message : messages) {
            switch (message.getMessageType()) {
                case SYSTEM -> items.add(Map.of("role", "system", "content", message.getText()));
                case USER -> items.add(Map.of("role", "user", "content", message.getText()));
                case ASSISTANT -> {
                    AssistantMessage assistant = (AssistantMessage) message;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("role", "assistant");
                    item.put("content", hasText(assistant.getText()) ? assistant.getText() : "");
                    if (!assistant.getToolCalls().isEmpty()) {
                        item.put("tool_calls", assistant.getToolCalls().stream().map(call -> Map.of(
                                "id", call.id(), "type", "function",
                                "function", Map.of("name", call.name(), "arguments", call.arguments()))).toList());
                    }
                    items.add(item);
                }
                case TOOL -> {
                    for (ToolResponseMessage.ToolResponse response : ((ToolResponseMessage) message).getResponses()) {
                        items.add(Map.of("role", "tool", "tool_call_id", response.id(), "content", response.responseData()));
                    }
                }
            }
        }
        return items;
    }

    @Override
    Reply parse(JsonNode response) {
        JsonNode message = response.path("choices").path(0).path("message");
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode call : message.path("tool_calls")) {
            calls.add(new ToolCall(call.path("id").asText(), call.path("function").path("name").asText(),
                    call.path("function").path("arguments").asText()));
        }
        return new Reply(message.path("content").asText(""), calls);
    }

    /**
     * 流式分片合并。一个 tool_call 会拆成多片：首片带 id 和 name，后续只带 arguments 片段，用 index 区分是第几个调用；
     * 有的网关还会把多个调用放进同一片。按 index 归并即可同时兼容这两种情况（LangChain4j、OpenAI SDK 也是这样做的）。
     */
    @Override
    Reply aggregate(Iterable<String> events, Consumer<String> onDelta) {
        StringBuilder text = new StringBuilder();
        Map<Integer, PartialCall> calls = new TreeMap<>();
        for (String data : events) {
            if (data == null || data.isBlank() || "[DONE]".equals(data)) {
                continue;
            }
            JsonNode chunk = readTree(data);
            if (chunk.has("error")) {
                throw new IllegalStateException("模型调用失败：" + chunk.path("error").path("message").asText(data));
            }
            JsonNode delta = chunk.path("choices").path(0).path("delta");
            String content = delta.path("content").asText("");
            if (!content.isEmpty()) {
                text.append(content);
                onDelta.accept(content);
            }
            for (JsonNode part : delta.path("tool_calls")) {
                // 缺少 index 的网关：带 id 视为新调用，否则续接上一个
                int index = part.has("index") ? part.path("index").asInt()
                        : Math.max(0, calls.size() - (part.hasNonNull("id") ? 0 : 1));
                PartialCall call = calls.computeIfAbsent(index, i -> new PartialCall());
                if (part.hasNonNull("id")) {
                    call.id = part.path("id").asText();
                }
                if (part.path("function").hasNonNull("name")) {
                    call.name = part.path("function").path("name").asText();
                }
                call.arguments.append(part.path("function").path("arguments").asText(""));
            }
        }
        return new Reply(text.toString(), calls.values().stream()
                .map(c -> new ToolCall(c.id, c.name, c.arguments.toString())).toList());
    }

    /** 流式中拼接到一半的 tool_call。 */
    private static final class PartialCall {
        private String id = "";
        private String name = "";
        private final StringBuilder arguments = new StringBuilder();
    }

    private Map<String, Object> functionTool(ToolSpec spec) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", spec.name());
        function.put("description", spec.description());
        function.put("parameters", spec.jsonSchema());
        function.put("strict", properties.isStrictTools());
        return Map.of("type", "function", "function", function);
    }
}
