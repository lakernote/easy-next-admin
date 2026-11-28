package com.laker.admin.module.assistant.agent;

import com.laker.admin.module.assistant.hitl.PendingAction;
import com.laker.admin.module.assistant.hitl.UserChoice;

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

    public static AgentResult waitFor(PendingAction action) {
        Status status = action.status();
        String reply = status == Status.NEED_CONFIRM
                ? "已生成「" + action.title() + "」草稿，请核对后点击“确认”，确认前不会提交。"
                : "「" + action.title() + "」还需要补充：" + action.missingLabels() + "。";
        return new AgentResult(status, reply, action, null);
    }

    public static AgentResult ask(UserChoice choice) {
        return new AgentResult(Status.NEED_CHOICE, choice.question(), null, choice);
    }
}
