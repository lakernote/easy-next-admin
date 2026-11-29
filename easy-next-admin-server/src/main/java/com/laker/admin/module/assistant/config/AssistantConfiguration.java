package com.laker.admin.module.assistant.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.ThreadPoolExecutor;

/** 助手配置属性 + SSE 线程池。模型客户端见 agent/OpenAi*LlmClient。 */
@Configuration
@EnableConfigurationProperties(AssistantProperties.class)
public class AssistantConfiguration {

    public static final String STREAM_EXECUTOR_BEAN = "assistantStreamExecutor";
    public static final String HEARTBEAT_SCHEDULER_BEAN = "assistantSseHeartbeatScheduler";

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
