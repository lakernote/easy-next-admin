package com.laker.admin.module.assistant.tool;

import com.laker.admin.module.assistant.agent.AgentContext;

import java.util.List;
import java.util.Map;

/**
 * 写 Tool：分两步执行，中间必须有人确认。
 *
 * <pre>
 * 模型调用 → 缺必填参数？→ 是：生成“补充参数”卡片，等用户补充（不调用本类）
 *                       → 否：prepare() 生成草稿 → “确认”卡片 → 用户点确认 → commit()
 * </pre>
 */
public non-sealed interface WriteTool extends AssistantTool {

    /**
     * 校验参数并生成草稿，<b>不能写库</b>。参数不合法时抛异常，异常信息会回填给模型让它修正。
     *
     * @param args 必填参数已齐全
     */
    Draft prepare(Map<String, Object> args, AgentContext context);

    /**
     * 用户点击“确认”后执行真正的写操作，返回给用户看的结果文案。
     *
     * @param args {@link Draft#args()}，即草稿保存的规范化参数，不再经过模型
     */
    String commit(Map<String, Object> args, AgentContext context);

    /**
     * 草稿。
     *
     * @param fields 确认卡片上展示的字段
     * @param args   确认后传给 {@link #commit} 的参数
     */
    record Draft(List<Field> fields, Map<String, Object> args) {
        public Draft {
            fields = List.copyOf(fields);
            args = Map.copyOf(args);
        }
    }

    record Field(String label, String value) {
    }
}
