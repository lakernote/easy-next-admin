package com.laker.admin.module.assistant.hitl;

import com.laker.admin.module.assistant.tool.ToolSpec;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Agent Loop 内置的控制 Tool {@code ask_user_choice}：模型用它向用户提选择题，结果是一张只有选项的 {@link PendingAction}。
 * 它不是业务 Tool，不进 ToolRegistry。
 */
public final class AskUserChoice {

    public static final ToolSpec SPEC = new ToolSpec(
            "ask_user_choice",
            "向用户提问",
            "当用户意图存在多个明确可能、需要用户拍板时调用，例如问题可能指向多个功能、日期有歧义。"
                    + "用户意图明确时不要调用；不要用它收集工具缺少的必填参数（系统会自动让用户补充），也不要用它追问选填参数。",
            List.of(
                    ToolSpec.Param.required("question", "问题", "string", "向用户提出的问题，一句话"),
                    ToolSpec.Param.required("options", "选项", "array", "2-6 个简短选项；用户也可以不选、直接输入"),
                    ToolSpec.Param.optional("multiple", "是否多选", "boolean", "是否允许多选，默认单选")
            ));

    private AskUserChoice() {
    }

    /** 解析模型参数；问题为空或选项不足 2 个、超过 6 个时抛 IllegalArgumentException，回填给模型修正。 */
    public static PendingAction card(Map<String, Object> args, LocalDateTime now) {
        Object question = args.get("question");
        if (question == null || String.valueOf(question).isBlank()) {
            throw new IllegalArgumentException("question 不能为空");
        }
        List<String> options = args.get("options") instanceof List<?> list
                ? list.stream().filter(Objects::nonNull).map(o -> String.valueOf(o).trim())
                        .filter(o -> !o.isEmpty()).distinct().toList()
                : List.of();
        if (options.size() < 2 || options.size() > 6) {
            throw new IllegalArgumentException("options 需要 2-6 个不重复的选项");
        }
        return PendingAction.ask(String.valueOf(question).trim(), options, Boolean.TRUE.equals(args.get("multiple")), now);
    }
}
