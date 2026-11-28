package com.laker.admin.module.assistant.config;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.NoopApiKey;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;

/** 模型客户端 + SSE 线程池。 */
@Configuration
@EnableConfigurationProperties(AssistantProperties.class)
public class AssistantConfiguration {

    public static final String STREAM_EXECUTOR_BEAN = "assistantStreamExecutor";
    public static final String HEARTBEAT_SCHEDULER_BEAN = "assistantSseHeartbeatScheduler";

    /** OpenAI 兼容协议的 ChatModel；Tool 只声明不执行，执行权在 AgentLoop。 */
    @Bean
    public ChatModel assistantChatModel(RestClient.Builder restClientBuilder, AssistantProperties properties) {
        AssistantProperties.Model model = properties.getModel();
        Duration timeout = model.getTimeout();
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        OpenAiApi.Builder api = OpenAiApi.builder()
                .baseUrl(model.getBaseUrl())
                .completionsPath(model.getCompletionsPath())
                .restClientBuilder(restClientBuilder.requestFactory(requestFactory))
                // 流式走 WebClient；用 JDK HttpClient，避免引入 Netty
                .webClientBuilder(WebClient.builder().clientConnector(new JdkClientHttpConnector(
                        HttpClient.newBuilder().connectTimeout(timeout).build())));
        if (model.getApiKey() == null || model.getApiKey().isBlank()) {
            api.apiKey(new NoopApiKey());
        } else {
            api.apiKey(model.getApiKey());
        }
        return OpenAiChatModel.builder()
                .openAiApi(api.build())
                // 其余参数由 SpringAiLlmClient 每次请求设置
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(model.getModel())
                        .internalToolExecutionEnabled(false)
                        .build())
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).build())
                .build();
    }

    /** 不设置 TaskDecorator：登录上下文由 Controller 显式传入并在 finally 清理。 */
    @Bean(name = STREAM_EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor assistantStreamExecutor(AssistantProperties properties) {
        AssistantProperties.Runtime runtime = properties.getRuntime();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(runtime.getExecutorCoreSize());
        executor.setMaxPoolSize(runtime.getExecutorMaxSize());
        executor.setQueueCapacity(runtime.getExecutorQueueCapacity());
        executor.setThreadNamePrefix("assistant-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        return executor;
    }

    @Bean(name = HEARTBEAT_SCHEDULER_BEAN)
    public ThreadPoolTaskScheduler assistantSseHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("assistant-heartbeat-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
