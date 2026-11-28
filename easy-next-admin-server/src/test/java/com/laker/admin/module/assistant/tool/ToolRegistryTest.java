package com.laker.admin.module.assistant.tool;

import com.laker.admin.module.assistant.tool.help.HelpDocIndex;
import com.laker.admin.module.assistant.tool.help.HelpDocSearchTool;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ToolRegistryTest {

    @Test
    void marksOnlyWriteToolDescriptionsForTheModel() {
        WriteTool leave = mock(WriteTool.class);
        org.mockito.Mockito.when(leave.spec()).thenReturn(new ToolSpec("leave_apply", "请假申请", "起草请假", List.of()));
        ToolRegistry registry = new ToolRegistry(List.of(new HelpDocSearchTool(new HelpDocIndex()), leave));

        assertThat(registry.specs()).extracting(ToolSpec::description)
                .satisfiesExactly(
                        read -> assertThat(read).doesNotStartWith(ToolRegistry.WRITE_MARK),
                        write -> assertThat(write).isEqualTo(ToolRegistry.WRITE_MARK + "起草请假"));
    }
}
