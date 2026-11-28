package com.laker.admin.module.assistant.tool;

import com.laker.admin.module.assistant.tool.help.HelpDocIndex;
import com.laker.admin.module.assistant.tool.help.HelpDocSearchTool;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HelpDocSearchToolTest {
    private final HelpDocSearchTool tool = new HelpDocSearchTool(new HelpDocIndex());

    @Test
    void findsLeaveApprovalSectionFromBuiltInDocs() {
        List<HelpDocIndex.Hit> hits = new HelpDocIndex().search("请假审批要走几步");

        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).chunk().doc()).isEqualTo("请假申请");
        assertThat(hits.get(0).chunk().section()).isEqualTo("审批流程");
    }

    @Test
    void findsPasswordSection() {
        List<HelpDocIndex.Hit> hits = new HelpDocIndex().search("怎么修改密码");

        assertThat(hits.get(0).chunk().section()).isEqualTo("修改密码");
    }

    @Test
    @SuppressWarnings("unchecked")
    void returnsEmptyHitsWithNoteWhenNothingMatches() {
        Map<String, Object> result = (Map<String, Object>) tool.execute(Map.of("query", "火星天气预报"), null);

        assertThat((List<?>) result.get("hits")).isEmpty();
        assertThat(result.get("note")).isEqualTo("帮助文档中没有找到相关内容");
    }

    @Test
    @SuppressWarnings("unchecked")
    void optionalTopKLimitsHits() {
        Map<String, Object> result = (Map<String, Object>) tool.execute(Map.of("query", "请假 审批 流程", "topK", 1), null);

        assertThat((List<?>) result.get("hits")).hasSize(1);
    }

    @Test
    void specRequiresQuery() {
        assertThat(tool.spec().params()).filteredOn(ToolSpec.Param::required)
                .extracting(ToolSpec.Param::name).containsExactly("query");
        assertThat(tool.spec().missing(Map.of("query", " "))).hasSize(1);
    }
}
