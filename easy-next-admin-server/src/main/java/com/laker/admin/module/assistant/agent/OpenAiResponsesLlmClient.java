package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.core.type.TypeReference;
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
import java.util.function.Consumer;

/**
 * OpenAI Responses API（{@code POST /v1/responses}）客户端，默认实现。GPT‑6.2 系列的 Tool 调用只支持这个接口。
 *
 * <pre>
 * 消息数组 → input 条目：
 *   system                 → {"role":"developer","content":...}
 *   user / assistant 文本  → {"role":"user|assistant","content":...}
 *   assistant 的 tool_call → 本轮模型的原始 output 条目原样回传（reasoning + function_call）
 *   tool 结果              → {"type":"function_call_output","call_id","output"}
 * 返回 output 条目：message.output_text → 文本；function_call → ToolCall；全部条目另存为 rawOutput
 * </pre>
 * 模型可以一次返回多个 function_call（并行调用），AgentLoop 逐个处理。
 * 无状态调用（store=false）：每次都把完整消息数组发过去。推理模型调用 Tool 后，官方要求把同一次返回的
 * reasoning 条目（store=false 时带 encrypted_content）连同 Tool 结果一起回传，模型才能接着之前的推理继续；
 * 所以 tool_call 消息回放时直接用 rawOutput。历史消息只存文字，跨轮不回传推理。
 */
@Component
@ConditionalOnProperty(prefix = "easy.assistant.model", name = "api", havingValue = "responses", matchIfMissing = true)
public class OpenAiResponsesLlmClient extends OpenAiHttpLlmClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    public OpenAiResponsesLlmClient(AssistantProperties properties, ObjectMapper mapper) {
        super(properties, mapper, properties.getModel().getResponsesPath());
    }

    @Override
    Map<String, Object> request(List<Message> messages, List<ToolSpec> tools, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", properties.getModel());
        body.put("input", input(messages));
        if (!tools.isEmpty()) {
            body.put("tools", tools.stream().map(this::functionTool).toList());
        }
        // reasoning-effort：为空 = 普通模型，不发推理参数；none = 关闭推理；low 等 = 开启推理，并要回推理条目
        String effort = properties.getReasoningEffort();
        if (hasText(effort)) {
            body.put("reasoning", Map.of("effort", effort));
            if (!"none".equals(effort)) {
                body.put("include", List.of("reasoning.encrypted_content"));
            }
        }
        if (properties.getTemperature() != null) {
            body.put("temperature", properties.getTemperature());
        }
        if (properties.getMaxCompletionTokens() != null) {
            body.put("max_output_tokens", properties.getMaxCompletionTokens());
        }
        body.put("store", false);
        body.put("stream", stream);
        return body;
    }

    static List<Map<String, Object>> input(List<Message> messages) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Message message : messages) {
            switch (message.getMessageType()) {
                case SYSTEM -> items.add(Map.of("role", "developer", "content", message.getText()));
                case USER -> items.add(Map.of("role", "user", "content", message.getText()));
                case ASSISTANT -> {
                    AssistantMessage assistant = (AssistantMessage) message;
                    if (assistant.getMetadata().get(AgentLoop.RAW_OUTPUT) instanceof List<?> raw) {
                        raw.forEach(item -> items.add(MAPPER.convertValue(item, MAP)));
                        continue;
                    }
                    if (hasText(assistant.getText())) {
                        items.add(Map.of("role", "assistant", "content", assistant.getText()));
                    }
                    for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                        items.add(Map.of("type", "function_call", "call_id", call.id(),
                                "name", call.name(), "arguments", call.arguments()));
                    }
                }
                case TOOL -> {
                    for (ToolResponseMessage.ToolResponse response : ((ToolResponseMessage) message).getResponses()) {
                        items.add(Map.of("type", "function_call_output", "call_id", response.id(),
                                "output", response.responseData()));
                    }
                }
            }
        }
        return items;
    }

    /** 流式事件：文本增量实时回调；以 response.completed 里的完整 output 为准取 tool_calls。 */
    @Override
    Reply aggregate(Iterable<String> events, Consumer<String> onDelta) {
        for (String data : events) {
            if (data == null || data.isBlank() || "[DONE]".equals(data)) {
                continue;
            }
            JsonNode event = readTree(data);
            switch (event.path("type").asText()) {
                case "response.output_text.delta" -> onDelta.accept(event.path("delta").asText());
                case "response.completed", "response.incomplete" -> {
                    return parse(event.path("response"));
                }
                case "response.failed", "error" -> throw new IllegalStateException("模型调用失败：" + errorOf(event));
                default -> {
                }
            }
        }
        throw new IllegalStateException("模型流式响应意外结束");
    }

    @Override
    Reply parse(JsonNode response) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        List<JsonNode> raw = new ArrayList<>();
        for (JsonNode item : response.path("output")) {
            raw.add(item);
            switch (item.path("type").asText()) {
                case "message" -> item.path("content").forEach(part -> {
                    if ("output_text".equals(part.path("type").asText())) {
                        text.append(part.path("text").asText());
                    }
                });
                case "function_call" -> calls.add(new ToolCall(item.path("call_id").asText(),
                        item.path("name").asText(), item.path("arguments").asText()));
                default -> {
                }
            }
        }
        return new Reply(text.toString(), calls, calls.isEmpty() ? List.of() : raw);
    }

    private Map<String, Object> functionTool(ToolSpec spec) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("type", "function");
        tool.put("name", spec.name());
        tool.put("description", spec.description());
        tool.put("parameters", spec.jsonSchema());
        tool.put("strict", properties.isStrictTools());
        return tool;
    }

    /** error 事件：{"type":"error","message"}；response.failed：{"response":{"error":{"message"}}}。 */
    private static String errorOf(JsonNode event) {
        JsonNode message = event.has("response") ? event.path("response").path("error").path("message") : event.path("message");
        return message.asText(event.toString());
    }
}
