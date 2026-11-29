package com.laker.admin.module.assistant.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laker.admin.module.assistant.config.AssistantProperties;
import com.laker.admin.module.assistant.tool.ToolSpec;
import org.springframework.ai.chat.messages.Message;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * OpenAI 两种接口共用的 HTTP 部分：非流式 POST 拿整段 JSON，流式 POST 逐条读 SSE 的 data。
 * 子类只做协议转换：{@link #request} 组请求体，{@link #parse} 解析整段响应，{@link #aggregate} 合并流式事件。
 */
abstract class OpenAiHttpLlmClient implements LlmClient {
    private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE = new ParameterizedTypeReference<>() {
    };

    protected final AssistantProperties.Model properties;
    private final ObjectMapper mapper;
    private final RestClient rest;
    private final WebClient web;

    OpenAiHttpLlmClient(AssistantProperties properties, ObjectMapper mapper, String path) {
        this.properties = properties.getModel();
        this.mapper = mapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(this.properties.getTimeout());
        factory.setReadTimeout(this.properties.getTimeout());
        String url = this.properties.getBaseUrl() + path;
        Consumer<HttpHeaders> auth = headers -> {
            if (hasText(this.properties.getApiKey())) {
                headers.setBearerAuth(this.properties.getApiKey());
            }
        };
        this.rest = RestClient.builder().requestFactory(factory).baseUrl(url).defaultHeaders(auth).build();
        // 流式用 JDK HttpClient，避免引入 Netty
        this.web = WebClient.builder().baseUrl(url).defaultHeaders(auth)
                .clientConnector(new JdkClientHttpConnector(HttpClient.newBuilder()
                        .connectTimeout(this.properties.getTimeout()).build()))
                .build();
    }

    @Override
    public final Reply chat(List<Message> messages, List<ToolSpec> tools, Consumer<String> onDelta) {
        Map<String, Object> body = request(messages, tools, properties.isStreamingEnabled());
        if (!properties.isStreamingEnabled()) {
            String json = rest.post().contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(String.class);
            return parse(readTree(json));
        }
        // 关闭 Stream 会取消订阅：用户停止时不再继续消耗模型 Token
        try (var events = web.post().contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body).retrieve().bodyToFlux(SSE)
                .timeout(properties.getTimeout()).toStream(1)) {
            return aggregate(events.map(ServerSentEvent::data)::iterator, onDelta);
        }
    }

    abstract Map<String, Object> request(List<Message> messages, List<ToolSpec> tools, boolean stream);

    abstract Reply parse(JsonNode response);

    /** @param events SSE 每条 data 的原始字符串 */
    abstract Reply aggregate(Iterable<String> events, Consumer<String> onDelta);

    protected JsonNode readTree(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("模型返回的不是合法 JSON", e);
        }
    }

    protected static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
