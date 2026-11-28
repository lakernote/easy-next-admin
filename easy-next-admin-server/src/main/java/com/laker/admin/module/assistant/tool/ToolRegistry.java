package com.laker.admin.module.assistant.tool;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 收集所有 {@link AssistantTool} Bean，按函数名查找。
 * 发给模型的写 Tool 描述统一加“【写操作】”前缀，System Prompt 据此说明写操作规则，无需点名具体 Tool。
 */
@Component
public class ToolRegistry {
    static final String WRITE_MARK = "【写操作】";

    private final Map<String, AssistantTool> tools = new LinkedHashMap<>();

    public ToolRegistry(List<AssistantTool> tools) {
        tools.forEach(tool -> {
            if (this.tools.put(tool.spec().name(), tool) != null) {
                throw new IllegalStateException("Tool 名称重复: " + tool.spec().name());
            }
        });
    }

    public List<ToolSpec> specs() {
        return tools.values().stream()
                .map(tool -> tool instanceof WriteTool ? tool.spec().withDescriptionPrefix(WRITE_MARK) : tool.spec())
                .toList();
    }

    public Optional<AssistantTool> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }
}
