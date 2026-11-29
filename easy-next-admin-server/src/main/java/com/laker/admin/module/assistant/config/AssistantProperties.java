package com.laker.admin.module.assistant.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** 助手配置，前缀 {@code easy.assistant}。 */
@Data
@ConfigurationProperties(prefix = "easy.assistant")
public class AssistantProperties {

    private Model model = new Model();
    private Runtime runtime = new Runtime();

    @Data
    public static class Model {
        /**
         * 调用哪种接口：{@code responses}（默认，OpenAI Responses API，GPT‑6.2 等新模型的 Tool 调用只支持它）
         * 或 {@code chat-completions}（Chat Completions，兼容各类 OpenAI 兼容网关和本地模型）。
         */
        private String api = "responses";
        private String baseUrl = "https://api.openai.com/v1";
        private String responsesPath = "/responses";
        private String completionsPath = "/chat/completions";
        /** 为空时不发送 Authorization 头（本地模型）。 */
        private String apiKey;
        private String model = "gpt-6-luna";
        /** 单次模型调用超时；开启推理时模型会先“思考”，不宜太短。 */
        private Duration timeout = Duration.ofSeconds(60);
        /** 推理开关：none 关闭（默认）；low / medium / high 开启；为空不发送（不认识该参数的模型置空）。 */
        private String reasoningEffort = "none";
        /** 为空不发送。OpenAI 新模型不要设置；reasoning-effort 置空的普通模型建议 0。 */
        private Double temperature;
        /** 单次输出上限（Responses: max_output_tokens；Chat Completions: max_completion_tokens），含思考 Token。 */
        private Integer maxCompletionTokens = 4000;
        /** Tool 定义是否以 strict 模式发送（OpenAI 推荐开启）；模型网关不支持时关闭。 */
        private boolean strictTools = true;
        /** 是否流式输出（逐字显示）。 */
        private boolean streamingEnabled = true;
        /** 一轮对话最多调用模型几次，防止 Tool 调用死循环。 */
        private int maxSteps = 5;
    }

    @Data
    public static class Runtime {
        /** SSE 连接最长保持时间。 */
        private Duration streamTimeout = Duration.ofMinutes(3);
        /** SSE 心跳间隔，防止网关断开空闲连接。 */
        private Duration heartbeatInterval = Duration.ofSeconds(15);
        /** 执行 Agent 的线程池，满了直接拒绝并提示“繁忙”。 */
        private int executorCoreSize = 8;
        private int executorMaxSize = 32;
        private int executorQueueCapacity = 32;
    }
}
