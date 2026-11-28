package com.laker.admin.module.assistant.tool.help;

import com.laker.admin.module.assistant.agent.AgentContext;
import com.laker.admin.module.assistant.tool.ReadTool;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 读 Tool 示例：检索系统帮助文档，结果回填给模型，由模型组织答案。 */
@Component
public class HelpDocSearchTool implements ReadTool {

    private static final ToolSpec SPEC = new ToolSpec(
            "help_doc_search",
            "查询帮助文档",
            "检索本系统的帮助文档（功能入口、操作步骤、业务规则）。"
                    + "用户问“怎么做、在哪里、是什么、有什么规则”等产品使用问题时调用；闲聊或要办理业务时不要调用。"
                    + "只根据返回的 hits 回答，并在末尾注明“来源：《doc》”；hits 为空时如实说明帮助文档里没有相关说明。",
            List.of(
                    ToolSpec.Param.required("query", "检索词", "string",
                            "检索关键词，提炼用户问题中的名词，例如“请假 审批 流程”"),
                    ToolSpec.Param.optional("topK", "返回条数", "integer",
                            "返回的文档片段数，1~5。用户要求“多给几条”时再调大，否则传 null").withDefault(HelpDocIndex.DEFAULT_TOP_K)));

    private final HelpDocIndex index;

    public HelpDocSearchTool(HelpDocIndex index) {
        this.index = index;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    /** 返回 {@code {"hits":[{"doc","section","content"}]}}；没命中时 hits 为空并附提示。 */
    @Override
    public Object execute(Map<String, Object> args, AgentContext context) {
        List<HelpDocIndex.Hit> hits = index.search(String.valueOf(args.getOrDefault("query", "")), topK(args.get("topK")));
        if (hits.isEmpty()) {
            return Map.of("hits", List.of(), "note", "帮助文档中没有找到相关内容");
        }
        return Map.of("hits", hits.stream()
                .map(hit -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("doc", hit.chunk().doc());
                    item.put("section", hit.chunk().section());
                    item.put("content", hit.chunk().content());
                    return item;
                })
                .toList());
    }

    private static int topK(Object value) {
        try {
            return value == null ? HelpDocIndex.DEFAULT_TOP_K : Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("topK 应为 1~5 的整数");
        }
    }
}
