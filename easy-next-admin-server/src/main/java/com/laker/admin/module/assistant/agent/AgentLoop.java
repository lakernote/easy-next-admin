package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.laker.admin.infrastructure.json.EasyJsonCodec;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.hitl.AskUserChoice;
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
 *     for call in reply.tool_calls:                  // 模型可能一次给多个调用（并行调用），按顺序处理
 *         参数不是 JSON / Tool 不存在 → messages += tool(错误)        // 让模型自己修正
 *         会出卡（选择题 / 缺必填 / 写）且本轮已有 card → messages += tool(“未执行”)，记入 skipped  // 不执行 prepare
 *         ask_user_choice           → card = 选择题
 *         调用的是当前卡片的 Tool     → args = 卡片.args + 本次非 null 参数   // 模型只需给新增 / 改动的参数
 *         缺必填参数（读写一样）     → card = 补参数
 *         ReadTool                  → messages += tool(结果)          // 读没有副作用，照常执行
 *         WriteTool                 → prepare() → card = 确认；参数非法 → messages += tool(错误)
 *     if card:
 *         summary = 本轮查到过数据 ? llm.chat(messages, 无 tools) : ""    // 只在有内容要组织时多调一次
 *         return WAITING(card)，回复 = summary + 卡片问题 + skipped
 * </pre>
 * 卡片问题（“确认前不会提交”“还需补充 xx”）和“另有 xx 未办理”由后端固定生成，模型的文字不能覆盖。
 * 一个会话同时只有一张卡片；补充 / 修改草稿会生成新版卡片（新 id），并标出改动字段。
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

    /** 本轮的状态：至多一张卡片、是否查到过数据、因已有卡片而跳过的事项。 */
    private static final class Turn {
        /** 本轮开始时会话上的草稿：补充 / 修改时作为合并基础 */
        final PendingAction draft;
        PendingAction card;
        boolean readData;
        final List<String> skipped = new ArrayList<>();

        Turn(PendingAction draft) {
            this.draft = draft;
        }
    }

    public AgentResult run(List<Message> prompt, AgentContext context, AgentListener listener) {
        return run(prompt, context, null, listener);
    }

    /** @param draft 会话当前的草稿（可为 null）：模型再次调用同一个 Tool 时，参数在它的基础上合并 */
    public AgentResult run(List<Message> prompt, AgentContext context, PendingAction draft, AgentListener listener) {
        List<Message> messages = new ArrayList<>(prompt);
        List<ToolSpec> specs = new ArrayList<>(tools.specs());
        specs.add(AskUserChoice.SPEC);
        Turn turn = new Turn(draft);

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
                handle(call, context, listener, messages, turn);
            }
            if (turn.card != null) {
                String summary = turn.readData ? summarize(messages, listener) : "";
                return AgentResult.waitFor(turn.card, summary, turn.skipped);
            }
        }
        return AgentResult.answered("这个问题步骤较多，我没能在限定步数内完成，请换个说法或拆小一点再试。");
    }

    /** 处理一个 tool_call：结果回填到 messages、卡片记到 turn。 */
    private void handle(LlmClient.ToolCall call, AgentContext context, AgentListener listener,
                              List<Message> messages, Turn turn) {
        Map<String, Object> args;
        try {
            args = parseArgs(call.arguments());
        } catch (RuntimeException e) {
            observe(messages, call, error("参数不是合法 JSON 对象"));
            return;
        }
        if (AskUserChoice.SPEC.name().equals(call.name())) {
            if (turn.card != null) {
                skip(messages, call, AskUserChoice.SPEC.title(), turn);
                return;
            }
            try {
                setCard(messages, call, turn, AskUserChoice.card(args, context.now().toLocalDateTime()));
            } catch (IllegalArgumentException e) {
                observe(messages, call, error(e.getMessage()));
            }
            return;
        }
        AssistantTool tool = tools.find(call.name()).orElse(null);
        if (tool == null) {
            observe(messages, call, error("不存在工具 " + call.name()));
            return;
        }
        ToolSpec spec = tool.spec();
        if (turn.draft != null && spec.name().equals(turn.draft.tool())) {
            Map<String, Object> merged = new LinkedHashMap<>(turn.draft.args());
            merged.putAll(args);
            args = merged;
        }
        // 选填：没给就用默认值，不追问；必填：缺了就出卡让用户补（读写一致）
        args = spec.withDefaults(args);
        boolean missing = !spec.missing(args).isEmpty();
        if ((missing || tool instanceof WriteTool) && turn.card != null) {
            skip(messages, call, spec.title(), turn);
            return;
        }
        listener.progress("调用工具：" + spec.title());

        if (missing) {
            setCard(messages, call, turn, PendingAction.needInput(spec, tool instanceof WriteTool, args,
                    context.now().toLocalDateTime()));
        } else if (tool instanceof ReadTool read) {
            try {
                Object data = read.execute(args, context);
                observe(messages, call, result(true, "data", data == null ? Map.of() : data));
                turn.readData = true;
            } catch (RuntimeException e) {
                log.warn("Read tool {} failed: {}", spec.name(), e.getMessage());
                observe(messages, call, error(e.getMessage()));
            }
        } else {
            try {
                List<WriteTool.Field> fields = ((WriteTool) tool).prepare(args, context);
                setCard(messages, call, turn, PendingAction.needConfirm(spec, args, fields, context.now().toLocalDateTime()));
            } catch (IllegalArgumentException e) {
                observe(messages, call, error(e.getMessage()));
            }
        }
    }

    /**
     * 卡片作为 Tool 结果告诉模型：已弹给用户、尚未执行，提示语由系统负责。
     * 会话上同时只有一张卡片：一次性卡片（选择题、读 Tool 补参数）不能顶掉待确认的写草稿，改让模型直接用文字问。
     */
    private void setCard(List<Message> messages, LlmClient.ToolCall call, Turn turn, PendingAction card) {
        if (!card.write() && turn.draft != null && turn.draft.write()) {
            observe(messages, call, error("用户还有一张「" + turn.draft.title() + "」草稿待确认，为保留草稿本次不弹卡片；"
                    + "请直接用文字向用户提问（" + card.question() + "），有选项就列在回复里"));
            return;
        }
        turn.card = card.revisionOf(turn.draft);
        observe(messages, call, result(true, "data", Map.of("status", AgentResult.Status.WAITING.name(),
                "message", "卡片已弹给用户，尚未执行；卡片的提示语由系统固定展示，你不用再复述")));
    }

    private void skip(List<Message> messages, LlmClient.ToolCall call, String title, Turn turn) {
        turn.skipped.add(title);
        observe(messages, call, error("本轮已有一张待用户处理的卡片，此调用未执行；系统会提示用户处理完卡片后再办"));
    }

    /** 本轮查到过数据又出了卡：再调一次模型（不给 tools）组织查到的内容；失败返回空串，只展示固定提示。 */
    private String summarize(List<Message> messages, AgentListener listener) {
        listener.progress("正在整理回复");
        try {
            return llm.chat(messages, List.of(), delta(listener)).text();
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("Model failed after pending action: {}", e.getMessage());
            return "";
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
