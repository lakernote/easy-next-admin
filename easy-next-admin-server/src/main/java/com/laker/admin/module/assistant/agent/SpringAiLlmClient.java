package com.laker.admin.module.assistant.agent;

import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 用 Spring AI 调 OpenAI 兼容接口。只负责协议转换，不执行 Tool。 */
@Component
public class SpringAiLlmClient implements LlmClient {
    private final ChatModel chatModel;
    private final AssistantProperties.Model properties;

    public SpringAiLlmClient(ChatModel chatModel, AssistantProperties properties) {
        this.chatModel = chatModel;
        this.properties = properties.getModel();
    }

    @Override
    public Reply chat(List<Message> messages, List<ToolSpec> tools, Consumer<String> onDelta) {
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
                .model(properties.getModel())
                .temperature(properties.getTemperature())
                .reasoningEffort(hasText(properties.getReasoningEffort()) ? properties.getReasoningEffort() : null)
                .maxCompletionTokens(properties.getMaxCompletionTokens())
                // 只把 Tool 定义发给模型，不让 Spring AI 自动执行
                .internalToolExecutionEnabled(false);
        if (!tools.isEmpty()) {
            // OpenAI 不接受空的 tools 数组
            options.tools(tools.stream().map(this::functionTool).toList());
        }
        Prompt prompt = new Prompt(messages, options.build());
        if (!properties.isStreamingEnabled()) {
            return toReply(chatModel.call(prompt).getResult().getOutput());
        }
        // 关闭 Stream 会取消订阅：用户停止时不再继续消耗模型 Token
        try (var stream = chatModel.stream(prompt).timeout(properties.getTimeout()).toStream(1)) {
            return aggregate(stream::iterator, onDelta);
        }
    }

    /** 流式分片合并：文本实时回调；同一个 tool_call 会分多片到达，保留参数最长的那份。 */
    static Reply aggregate(Iterable<ChatResponse> chunks, Consumer<String> onDelta) {
        StringBuilder text = new StringBuilder();
        Map<String, AssistantMessage.ToolCall> calls = new LinkedHashMap<>();
        for (ChatResponse chunk : chunks) {
            for (Generation generation : chunk.getResults()) {
                AssistantMessage output = generation.getOutput();
                if (output == null) {
                    continue;
                }
                if (output.getText() != null && !output.getText().isEmpty()) {
                    text.append(output.getText());
                    onDelta.accept(output.getText());
                }
                for (AssistantMessage.ToolCall call : output.getToolCalls()) {
                    String key = call.id() == null || call.id().isBlank() ? "idx-" + calls.size() : call.id();
                    AssistantMessage.ToolCall previous = calls.get(key);
                    if (previous == null || length(call.arguments()) >= length(previous.arguments())) {
                        calls.put(key, call);
                    }
                }
            }
        }
        return new Reply(text.toString(), calls.values().stream()
                .map(c -> new ToolCall(c.id(), c.name(), c.arguments())).toList());
    }

    private static Reply toReply(AssistantMessage output) {
        return new Reply(output.getText(), output.getToolCalls().stream()
                .map(c -> new ToolCall(c.id(), c.name(), c.arguments())).toList());
    }

    private OpenAiApi.FunctionTool functionTool(ToolSpec spec) {
        return new OpenAiApi.FunctionTool(new OpenAiApi.FunctionTool.Function(
                spec.description(), spec.name(), spec.jsonSchema(), properties.isStrictTools()));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }
}
