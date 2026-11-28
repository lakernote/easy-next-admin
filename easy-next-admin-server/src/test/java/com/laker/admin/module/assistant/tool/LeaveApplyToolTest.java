package com.laker.admin.module.assistant.tool;

import com.laker.admin.module.assistant.tool.leave.LeaveApplyTool;
import com.laker.admin.module.workflow.leave.dto.LeaveApplyRequest;
import com.laker.admin.module.workflow.leave.dto.LeaveRequestView;
import com.laker.admin.module.workflow.leave.service.ILeaveRequestService;
import com.laker.admin.module.workflow.leave.support.LeavePeriodCalculator;
import com.laker.admin.module.workflow.leave.support.LeaveType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LeaveApplyToolTest {
    private final ILeaveRequestService service = mock(ILeaveRequestService.class);
    private final LeaveApplyTool tool = new LeaveApplyTool(service, new LeavePeriodCalculator());

    @Test
    void schemaExposesLeaveTypeEnumWithLabels() {
        ToolSpec.Param leaveType = tool.spec().params().get(0);

        assertThat(leaveType.options()).extracting(ToolSpec.Option::value).contains("ANNUAL", "SICK");
        assertThat(leaveType.display("ANNUAL")).isEqualTo("年假");
        assertThat(tool.spec().params()).filteredOn(ToolSpec.Param::required).extracting(ToolSpec.Param::name)
                .containsExactly("leaveType", "startTime", "endTime", "reason");
    }

    @Test
    void prepareCalculatesDaysWithoutWriting() {
        WriteTool.Draft draft = tool.prepare(Map.of(
                "leaveType", "annual",
                "startTime", "2026-07-09T09:00:00",
                "endTime", "2026-07-10T12:00:00",
                "reason", "回老家"), null);

        assertThat(draft.args()).containsEntry("leaveType", "ANNUAL").containsEntry("days", "1.5");
        assertThat(draft.fields()).extracting(WriteTool.Field::value)
                .containsExactly("年假", "2026-07-09 09:00", "2026-07-10 12:00", "1.5 天", "回老家");
    }

    @Test
    void prepareRejectsInvalidArgsWithReadableMessage() {
        assertThatThrownBy(() -> tool.prepare(Map.of("leaveType", "X", "startTime", "", "endTime", "", "reason", "r"), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("leaveType");
        assertThatThrownBy(() -> tool.prepare(Map.of("leaveType", "SICK", "startTime", "明天",
                "endTime", "2026-07-10T18:00:00", "reason", "r"), null))
                .hasMessageContaining("startTime 格式");
        assertThatThrownBy(() -> tool.prepare(Map.of("leaveType", "SICK", "startTime", "2026-07-10T18:00:00",
                "endTime", "2026-07-10T09:00:00", "reason", "r"), null))
                .hasMessageContaining("结束时间必须晚于开始时间");
    }

    @Test
    void commitSubmitsLeaveRequest() {
        LeaveRequestView view = new LeaveRequestView();
        view.setRequestNo("QJ001");
        when(service.apply(org.mockito.ArgumentMatchers.any())).thenReturn(view);

        String reply = tool.commit(Map.of("leaveType", "ANNUAL", "startTime", "2026-07-09T09:00",
                "endTime", "2026-07-09T18:00", "days", "1", "reason", "回老家"), null);

        ArgumentCaptor<LeaveApplyRequest> captor = ArgumentCaptor.forClass(LeaveApplyRequest.class);
        verify(service).apply(captor.capture());
        assertThat(captor.getValue().getLeaveType()).isEqualTo(LeaveType.ANNUAL);
        assertThat(captor.getValue().getDays()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(reply).contains("QJ001");
    }
}
