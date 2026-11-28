package com.laker.admin.module.assistant.tool;

import com.laker.admin.module.assistant.agent.AgentContext;

import java.util.Map;

/** 只读 Tool：查询、检索。 */
public non-sealed interface ReadTool extends AssistantTool {

    /**
     * 执行查询。返回值会被序列化成 JSON，作为 {@code role=tool} 消息回填给模型。
     * 抛出异常时，异常信息同样回填给模型，由模型决定改参数重试或向用户说明。
     *
     * @param args 模型给出的参数（已从 JSON 解析为 Map）
     */
    Object execute(Map<String, Object> args, AgentContext context);
}
