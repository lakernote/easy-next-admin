package com.laker.admin.module.assistant.hitl;

import com.laker.admin.module.assistant.tool.ToolSpec;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 模型发起的选择题。前端渲染成按钮，用户点选后把选项文字作为下一条普通消息发送，不直接触发写入。
 *
 * <p>它不是业务 Tool，而是 Agent Loop 内置的控制 Tool {@code ask_user_choice}：模型调用它时 Loop 暂停等人。</p>
 */
public record UserChoice(String question, List<String> options, boolean multiple) {

    public static final ToolSpec SPEC = new ToolSpec(
            "ask_user_choice",
            "向用户提问",
            "当用户意图存在多个明确可能、需要用户拍板时调用，例如问题可能指向多个功能、日期有歧义。"
                    + "不要用它收集工具缺少的必填参数（系统会自动让用户补充），也不要用它追问选填参数。",
            List.of(
                    ToolSpec.Param.required("question", "问题", "string", "向用户提出的问题，一句话"),
                    ToolSpec.Param.required("options", "选项", "array", "2-6 个简短选项"),
                    ToolSpec.Param.optional("multiple", "是否多选", "boolean", "是否允许多选，默认单选")
            ));

    /** 解析模型参数；问题为空或选项不足 2 个、超过 6 个时抛 IllegalArgumentException，回填给模型修正。 */
    public static UserChoice from(Map<String, Object> args) {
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
        return new UserChoice(String.valueOf(question).trim(), options, Boolean.TRUE.equals(args.get("multiple")));
    }
}
