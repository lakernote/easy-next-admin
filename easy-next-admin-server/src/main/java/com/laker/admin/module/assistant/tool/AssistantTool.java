package com.laker.admin.module.assistant.tool;

/**
 * 所有 Tool 的公共父接口。实现类注册成 Spring Bean 即自动出现在模型的 tools 列表里。
 *
 * <p>不要直接实现本接口，二选一：</p>
 * <ul>
 *   <li>{@link ReadTool}：只读，执行结果直接回填给模型，模型可继续推理（Agent Loop 继续）。</li>
 *   <li>{@link WriteTool}：写操作，只生成草稿，必须人工确认后才执行（Human in the Loop，Agent Loop 暂停）。</li>
 * </ul>
 */
public sealed interface AssistantTool permits ReadTool, WriteTool {

    ToolSpec spec();
}
