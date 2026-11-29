package com.laker.admin.module.assistant.tool.leave;

import com.laker.admin.common.exception.BusinessException;
import com.laker.admin.module.assistant.agent.AgentContext;
import com.laker.admin.module.assistant.tool.ToolSpec;
import com.laker.admin.module.assistant.tool.WriteTool;
import com.laker.admin.module.workflow.leave.dto.LeaveApplyRequest;
import com.laker.admin.module.workflow.leave.dto.LeaveRequestView;
import com.laker.admin.module.workflow.leave.support.LeaveType;
import com.laker.admin.module.workflow.leave.service.ILeaveRequestService;
import com.laker.admin.module.workflow.leave.support.LeavePeriodCalculator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/** 写 Tool 示例：发起请假申请（草稿 → 用户确认 → 提交审批流）。 */
@Component
public class LeaveApplyTool implements WriteTool {
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final ToolSpec SPEC = new ToolSpec(
            "leave_apply",
            "请假申请",
            "为当前用户起草请假申请，用户确认后提交审批流。用户明确要请假时调用；"
                    + "只是询问请假规则、流程时不要调用，应查询帮助文档。",
            List.of(
                    ToolSpec.Param.required("leaveType", "请假类型", "string", "请假类型代码")
                            .withOptions(LeaveType.agentCodes().stream()
                                    .map(code -> new ToolSpec.Option(code, LeaveType.displayLabel(code)))
                                    .toList()),
                    ToolSpec.Param.required("startTime", "开始时间", "string",
                            "开始时间，格式 yyyy-MM-ddTHH:mm:ss；未说明时段或“全天”从 09:00:00 开始，“下午”从 13:00:00 开始"),
                    ToolSpec.Param.required("endTime", "结束时间", "string",
                            "结束时间，格式 yyyy-MM-ddTHH:mm:ss；未说明时段或“全天”到 18:00:00 结束，“上午”到 12:00:00 结束"),
                    ToolSpec.Param.required("reason", "请假事由", "string", "请假事由，用户原话概括，不超过 500 字")
            ));

    private final ILeaveRequestService leaveRequestService;
    private final LeavePeriodCalculator periodCalculator;

    public LeaveApplyTool(ILeaveRequestService leaveRequestService, LeavePeriodCalculator periodCalculator) {
        this.leaveRequestService = leaveRequestService;
        this.periodCalculator = periodCalculator;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    /** 校验并生成确认卡片字段，不写库。 */
    @Override
    public List<Field> prepare(Map<String, Object> args, AgentContext context) {
        Leave leave = parse(args);
        return List.of(
                new Field("请假类型", leave.type().label()),
                new Field("开始时间", leave.start().format(DISPLAY)),
                new Field("结束时间", leave.end().format(DISPLAY)),
                new Field("请假天数", leave.days().stripTrailingZeros().toPlainString() + " 天"),
                new Field("请假事由", leave.reason()));
    }

    /** 用户确认后：用同一份参数重新校验，再提交审批流。 */
    @Override
    public String commit(Map<String, Object> args, AgentContext context) {
        Leave leave = parse(args);
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType(leave.type());
        request.setStartTime(leave.start());
        request.setEndTime(leave.end());
        request.setDays(leave.days());
        request.setReason(leave.reason());
        LeaveRequestView view = leaveRequestService.apply(request);
        return "已提交请假申请，单号 " + view.getRequestNo() + "，审批流程已启动，可在“我的流程”中跟踪进度。";
    }

    private record Leave(LeaveType type, LocalDateTime start, LocalDateTime end, BigDecimal days, String reason) {
    }

    /** 参数非法时抛 IllegalArgumentException：prepare 阶段回填给模型修正，commit 阶段提示给用户。 */
    private Leave parse(Map<String, Object> args) {
        LeaveType type = LeaveType.fromCode(text(args, "leaveType"))
                .orElseThrow(() -> new IllegalArgumentException("leaveType 无效，可选值：" + LeaveType.agentCodes()));
        LocalDateTime start = time(args, "startTime");
        LocalDateTime end = time(args, "endTime");
        String reason = text(args, "reason");
        if (reason.length() > 500) {
            throw new IllegalArgumentException("reason 不能超过 500 字");
        }
        try {
            return new Leave(type, start, end, periodCalculator.calculate(start, end), reason);
        } catch (BusinessException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    private static String text(Map<String, Object> args, String name) {
        Object value = args.get(name);
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static LocalDateTime time(Map<String, Object> args, String name) {
        try {
            return LocalDateTime.parse(text(args, name));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(name + " 格式应为 yyyy-MM-ddTHH:mm:ss");
        }
    }
}
