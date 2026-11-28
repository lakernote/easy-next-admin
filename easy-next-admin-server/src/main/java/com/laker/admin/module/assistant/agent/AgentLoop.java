package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.laker.admin.infrastructure.json.EasyJsonCodec;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.hitl.UserChoice;
import com.laker.admin.module.assistant.tool.AssistantTool;
import com.laker.admin.module.assistant.tool.ReadTool;
import com.laker.admin.module.assistant.tool.ToolRegistry;
import com.laker.admin.module.assistant.tool.ToolSpec;
import com.laker.admin.module.assistant.tool.WriteTool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Agent Loop：反复“调模型 → 执行 Tool → 把结果喂回模型”，直到模型给出答案或需要人介入。
 *
 * <pre>
 * for step in 1..maxSteps:
 *     reply = llm.chat(messages, tools)              // 最后一步不给 tools，强制模型总结
 *     if reply 没有 tool_calls: return ANSWERED(reply.text)
 *     messages += assistant(tool_calls)
 *     for call in reply.tool_calls:                  // 通常 1 个；有多个时按顺序处理，遇到暂停即返回，其余丢弃
 *         参数不是 JSON / Tool 不存在 → messages += tool(错误); continue      // 让模型自己修正
 *         ask_user_choice           → return NEED_CHOICE                    // 暂停，等用户点选（选项不合法则回填错误）
 *         args = 补上选填参数的默认值                                        // 选填缺失永远不暂停
 *         缺必填参数（读写一样）     → return NEED_INPUT                     // 暂停，先问用户，不执行 Tool
 *         ReadTool                  → messages += tool(结果); continue        // 继续循环
 *         WriteTool                 → prepare() → return NEED_CONFIRM       // 暂停，等用户确认
 *                                     参数非法 → messages += tool(错误); continue
 * </pre>
 */
@Slf4j
@Component
public class AgentLoop {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final LlmClient llm;
    private final ToolRegistry tools;
    private final EasyJsonCodec json;
    private final int maxSteps;

    public AgentLoop(LlmClient llm, ToolRegistry tools, EasyJsonCodec json, AssistantProperties properties) {
        this.llm = llm;
        this.tools = tools;
        this.json = json;
        this.maxSteps = Math.max(1, properties.getModel().getMaxSteps());
    }

    public AgentResult run(List<Message> prompt, AgentContext context, AgentListener listener) {
        List<Message> messages = new ArrayList<>(prompt);
        List<ToolSpec> specs = new ArrayList<>(tools.specs());
        specs.add(UserChoice.SPEC);

        for (int step = 1; step <= maxSteps; step++) {
            checkCancelled(listener);
            listener.progress(step == 1 ? "正在思考" : "正在整理结果");
            boolean lastStep = step == maxSteps;
            LlmClient.Reply reply = llm.chat(messages, lastStep ? List.of() : specs, delta(listener));

            if (reply.toolCalls().isEmpty()) {
                return AgentResult.answered(reply.text());
            }
            messages.add(AssistantMessage.builder()
                    .content(reply.text())
                    .toolCalls(reply.toolCalls().stream()
                            .map(c -> new AssistantMessage.ToolCall(c.id(), "function", c.name(), c.arguments()))
                            .toList())
                    .build());
            for (LlmClient.ToolCall call : reply.toolCalls()) {
                AgentResult pause = handle(call, context, listener, messages);
                if (pause != null) {
                    return pause;
                }
            }
        }
        return AgentResult.answered("这个问题步骤较多，我没能在限定步数内完成，请换个说法或拆小一点再试。");
    }

    /** 处理一个 tool_call：返回非 null 表示需要人介入，Loop 暂停；返回 null 表示结果已回填，继续循环。 */
    private AgentResult handle(LlmClient.ToolCall call, AgentContext context, AgentListener listener,
                               List<Message> messages) {
        Map<String, Object> args;
        try {
            args = parseArgs(call.arguments());
        } catch (RuntimeException e) {
            observe(messages, call, error("参数不是合法 JSON 对象"));
            return null;
        }
        if (UserChoice.SPEC.name().equals(call.name())) {
            try {
                return AgentResult.ask(UserChoice.from(args));
            } catch (IllegalArgumentException e) {
                observe(messages, call, error(e.getMessage()));
                return null;
            }
        }
        AssistantTool tool = tools.find(call.name()).orElse(null);
        if (tool == null) {
            observe(messages, call, error("不存在工具 " + call.name()));
            return null;
        }
        ToolSpec spec = tool.spec();
        listener.progress("调用工具：" + spec.title());

        // 选填：没给就用默认值，不追问；必填：缺了就暂停问用户（读写一致）
        args = spec.withDefaults(args);
        if (!spec.missing(args).isEmpty()) {
            return AgentResult.waitFor(PendingAction.needInput(spec, tool instanceof WriteTool, args,
                    context.now().toLocalDateTime()));
        }

        if (tool instanceof ReadTool read) {
            try {
                Object data = read.execute(args, context);
                observe(messages, call, result(true, "data", data == null ? Map.of() : data));
            } catch (RuntimeException e) {
                log.warn("Read tool {} failed: {}", spec.name(), e.getMessage());
                observe(messages, call, error(e.getMessage()));
            }
            return null;
        }

        WriteTool write = (WriteTool) tool;
        try {
            WriteTool.Draft draft = write.prepare(args, context);
            return AgentResult.waitFor(PendingAction.needConfirm(spec, args, draft, context.now().toLocalDateTime()));
        } catch (IllegalArgumentException e) {
            observe(messages, call, error(e.getMessage()));
            return null;
        }
    }

    /** 把 Tool 结果作为 role=tool 消息追加，模型下一步会看到。 */
    private static void observe(List<Message> messages, LlmClient.ToolCall call, String content) {
        messages.add(ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(call.id(), call.name(), content)))
                .build());
    }

    private String error(String message) {
        return result(false, "error", message == null ? "执行失败" : message);
    }

    /** Tool 结果统一格式：{"ok":true,"data":...} 或 {"ok":false,"error":"..."}。 */
    private String result(boolean ok, String key, Object value) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", ok);
        body.put(key, value);
        return json.toJson(body);
    }

    /** 解析参数并去掉 null 值：strict 模式下模型对不知道的参数一律传 null，去掉后由 ToolSpec 判断缺失。 */
    private Map<String, Object> parseArgs(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return Map.of();
        }
        Map<String, Object> parsed = json.fromJson(arguments, MAP);
        if (parsed == null) {
            throw new IllegalArgumentException("arguments is null");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        parsed.forEach((key, value) -> {
            if (value != null) {
                args.put(key, value);
            }
        });
        return args;
    }

    private static Consumer<String> delta(AgentListener listener) {
        return text -> {
            checkCancelled(listener);
            listener.delta(text);
        };
    }

    private static void checkCancelled(AgentListener listener) {
        if (listener.cancelled()) {
            throw new CancellationException("用户已停止");
        }
    }
}
