/**
 * 智能助手：一个最小但完整的 Tool-Calling Agent（带 Human-in-the-Loop）示例。
 *
 * <pre>
 * controller/    HTTP + SSE 入口
 * agent/         核心链路：AssistantAgent（一轮）→ PromptBuilder（上下文）→ AgentLoop（Function Call 循环）→ LlmClient（模型）
 * hitl/          Human in the Loop：PendingAction（唯一的卡片：选择/补参数/确认）、AskUserChoice（选择题 Tool）、ActionDecisionService（确认/取消）
 * tool/          Tool 协议：ReadTool / WriteTool / ToolSpec；help/ 帮助文档检索（读），leave/ 请假申请（写）
 * conversation/  状态：会话、消息、待处理草稿
 * config/        模型与线程池配置
 * </pre>
 *
 * 详细设计、Prompt、协议示例见 docs/assistant.md。
 */
package com.laker.admin.module.assistant;
