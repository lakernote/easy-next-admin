package com.laker.admin.module.assistant.agent;

import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.hitl.UserChoice;

import java.util.List;

/**
 * 一轮 Agent 的结局。除 ANSWERED / FAILED 外，其余状态都表示“Loop 暂停，等人”。
 *
 * @param action 仅 NEED_INPUT / NEED_CONFIRM 有值
 * @param choice 仅 NEED_CHOICE 有值
 */
public record AgentResult(Status status, String reply, PendingAction action, UserChoice choice) {

    public enum Status {
        /** 模型直接给出最终回答。 */
        ANSWERED,
        /** Tool（读或写）缺必填参数，等用户补充。 */
        NEED_INPUT,
        /** 写 Tool 草稿已生成，等用户点确认或取消。 */
        NEED_CONFIRM,
        /** 模型发起选择题，等用户点选。 */
        NEED_CHOICE,
        /** 模型不可用等异常。 */
        FAILED
    }

    public static AgentResult answered(String reply) {
        return new AgentResult(Status.ANSWERED, reply, null, null);
    }

    public static AgentResult failed(String reply) {
        return new AgentResult(Status.FAILED, reply, null, null);
    }

    /**
     * 出卡：回复 = 模型对本轮查询结果的总结（可为空）+ 系统固定提示。固定提示说明卡片状态和未办理事项，模型文字不能替代它。
     *
     * @param summary 模型写的总结，只在本轮查到过数据时才有
     * @param skipped 因已有卡片而未执行的事项名称
     */
    public static AgentResult waitFor(PendingAction action, String summary, List<String> skipped) {
        String notice = action.status() == Status.NEED_CONFIRM
                ? "已生成「" + action.title() + "」草稿，请核对后点击“确认”，确认前不会提交。"
                : "「" + action.title() + "」还需要补充：" + action.missingLabels() + "。";
        if (!skipped.isEmpty()) {
            notice += "另有 " + skipped.size() + " 项本轮未办理（" + String.join("、", skipped) + "），请先处理这张卡片，再告诉我继续。";
        }
        String reply = summary == null || summary.isBlank() ? notice : summary.strip() + "\n\n" + notice;
        return new AgentResult(action.status(), reply, action, null);
    }

    public static AgentResult ask(UserChoice choice) {
        return new AgentResult(Status.NEED_CHOICE, choice.question(), null, choice);
    }
}
