package com.laker.admin.module.assistant.tool;

import com.laker.admin.module.assistant.agent.AgentContext;

import java.util.List;
import java.util.Map;

/**
 * 写 Tool：分两步执行，中间必须有人确认。
 *
 * <pre>
 * 模型调用 → 缺必填参数？→ 是：生成“补充参数”卡片，等用户补充（不调用本类）
 *                       → 否：prepare(args) 校验并生成卡片字段 → 用户点确认 → commit(args)
 * </pre>
 * 两步用的是同一份 args（保存在草稿里，确认时不经过模型）；commit 应重新校验一次再写入。
 */
public non-sealed interface WriteTool extends AssistantTool {

    /**
     * 校验参数并生成确认卡片上展示的字段，<b>不能写库</b>。参数不合法时抛 IllegalArgumentException，
     * 异常信息会回填给模型让它修正。
     *
     * @param args 必填参数已齐全
     */
    List<Field> prepare(Map<String, Object> args, AgentContext context);

    /**
     * 用户点击“确认”后执行真正的写操作，返回给用户看的结果文案。
     *
     * @param args 与 prepare 相同的参数（草稿里保存的那份）
     */
    String commit(Map<String, Object> args, AgentContext context);

    /** 卡片上的一行：标签 + 展示值。 */
    record Field(String label, String value) {
    }
}
