package com.lk.sale.config;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Set;

/**
 * 给同步 {@link ChatModel} 包一层熔断器，保护外部 LLM 调用。
 *
 * 关键点：只重写 {@link #doChat(ChatRequest)}（真正的 HTTP 调用点），
 * 其余能力（listeners/provider/capabilities/请求参数）全部透传底层模型，
 * 这样 LangChain4j 默认的 chat() 流程里 TokenUsageLogger 等监听器仍只触发一次。
 */
@Slf4j
public class CircuitBreakerChatModel implements ChatModel {

    private static final String FALLBACK_TEXT = "AI 服务暂时不可用（已触发熔断保护），请稍后再试。";

    private final ChatModel delegate;
    private final CircuitBreaker circuitBreaker;

    public CircuitBreakerChatModel(ChatModel delegate, CircuitBreaker circuitBreaker) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        try {
            return circuitBreaker.executeSupplier(() -> delegate.doChat(request));
        } catch (CallNotPermittedException e) {
            // 熔断器开启：快速失败并降级为友好提示，避免长时间等待外部服务
            log.warn("熔断器 [{}] 已开启，同步请求被快速失败并降级", circuitBreaker.getName());
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(FALLBACK_TEXT))
                    .build();
        }
    }

    @Override
    public List<ChatModelListener> listeners() {
        return delegate.listeners();
    }

    @Override
    public ModelProvider provider() {
        return delegate.provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }
}
