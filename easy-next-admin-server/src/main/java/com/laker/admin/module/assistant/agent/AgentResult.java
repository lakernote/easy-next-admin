package com.laker.admin.module.assistant.agent;

import com.laker.admin.module.assistant.hitl.PendingAction;

import java.util.List;

/**
 * 一轮 Agent 的结局。
 *
 * @param action 仅 WAITING 有值：等用户处理的卡片
 */
public record AgentResult(Status status, String reply, PendingAction action) {

    public enum Status {
        /** 模型直接给出最终回答。 */
        ANSWERED,
        /** Loop 暂停，等用户处理卡片（选择 / 补充 / 确认）。 */
        WAITING,
        /** 模型不可用等异常。 */
        FAILED
    }

    public static AgentResult answered(String reply) {
        return new AgentResult(Status.ANSWERED, reply, null);
    }

    public static AgentResult failed(String reply) {
        return new AgentResult(Status.FAILED, reply, null);
    }

    /**
     * 出卡：回复 = 模型对本轮查询结果的总结（可为空）+ 卡片的问题 + 未办理事项。后两者由系统固定生成，模型文字不能替代。
     *
     * @param summary 模型写的总结，只在本轮查到过数据时才有
     * @param skipped 因已有卡片而未执行的事项名称
     */
    public static AgentResult waitFor(PendingAction action, String summary, List<String> skipped) {
        String notice = action.question();
        if (!skipped.isEmpty()) {
            notice += "另有 " + skipped.size() + " 项本轮未办理（" + String.join("、", skipped) + "），请先处理这张卡片，再告诉我继续。";
        }
        String reply = summary == null || summary.isBlank() ? notice : summary.strip() + "\n\n" + notice;
        return new AgentResult(Status.WAITING, reply, action);
    }
}
