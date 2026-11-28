package com.laker.admin.module.assistant.dto;

/**
 * SSE 事件，事件名与 {@code event} 字段相同：
 * <ul>
 *   <li>progress：阶段提示，text=“正在思考”/“调用工具：查询帮助文档”</li>
 *   <li>delta：模型流式文本片段，text=片段</li>
 *   <li>done：结束，response=最终结果</li>
 *   <li>error：失败，text=错误信息</li>
 * </ul>
 */
public record ChatStreamEvent(String event, String text, ChatResponse response) {

    public static ChatStreamEvent progress(String text) {
        return new ChatStreamEvent("progress", text, null);
    }

    public static ChatStreamEvent delta(String text) {
        return new ChatStreamEvent("delta", text, null);
    }

    public static ChatStreamEvent done(ChatResponse response) {
        return new ChatStreamEvent("done", null, response);
    }

    public static ChatStreamEvent error(String text) {
        return new ChatStreamEvent("error", text, null);
    }
}
