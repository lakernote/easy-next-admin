package com.laker.admin.module.assistant.agent;

/** Agent Loop 向外推送进度的回调，SSE 接口用它把进度和增量文本推给浏览器。 */
public interface AgentListener {

    /** 阶段提示，例如“正在思考”“调用工具：查询帮助文档”。 */
    void progress(String text);

    /** 模型流式输出的文本片段。 */
    void delta(String text);

    /** 用户是否已停止（关闭 SSE 连接）。Loop 在每次调用模型前和流式输出中检查。 */
    boolean cancelled();

    AgentListener NOOP = new AgentListener() {
        @Override
        public void progress(String text) {
        }

        @Override
        public void delta(String text) {
        }

        @Override
        public boolean cancelled() {
            return false;
        }
    };
}
