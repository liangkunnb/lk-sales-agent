package com.lk.sale.config;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 给流式 {@link StreamingChatModel} 包一层熔断器。
 *
 * 流式调用是异步的：doChat 发起后，结果通过 {@link StreamingChatResponseHandler} 回调返回。
 * 因此这里用 tryAcquirePermission() 手动抢占许可，再在回调里用 onSuccess/onError 记账，
 * 熔断开启时直接 onError(CallNotPermittedException)，由上层流式控制器的 onError 分支返回友好提示。
 */
@Slf4j
public class CircuitBreakerStreamingChatModel implements StreamingChatModel {

    private final StreamingChatModel delegate;
    private final CircuitBreaker circuitBreaker;

    public CircuitBreakerStreamingChatModel(StreamingChatModel delegate, CircuitBreaker circuitBreaker) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
        if (!circuitBreaker.tryAcquirePermission()) {
            log.warn("熔断器 [{}] 已开启，流式请求被快速失败", circuitBreaker.getName());
            handler.onError(CallNotPermittedException.createCallNotPermittedException(circuitBreaker));
            return;
        }
        delegate.doChat(request, new BreakerStreamingHandler(handler, circuitBreaker));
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

    /**
     * 把异步成功/失败回调记账到熔断器，同时把所有回调透传给上层 handler。
     */
    private static class BreakerStreamingHandler implements StreamingChatResponseHandler {

        private final StreamingChatResponseHandler target;
        private final CircuitBreaker breaker;
        private final long startNanos;

        BreakerStreamingHandler(StreamingChatResponseHandler target, CircuitBreaker breaker) {
            this.target = target;
            this.breaker = breaker;
            this.startNanos = System.nanoTime();
        }

        private long elapsedNanos() {
            return System.nanoTime() - startNanos;
        }

        @Override
        public void onPartialResponse(String partialResponse) {
            target.onPartialResponse(partialResponse);
        }

        @Override
        public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
            target.onPartialResponse(partialResponse, context);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking) {
            target.onPartialThinking(partialThinking);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking, PartialThinkingContext context) {
            target.onPartialThinking(partialThinking, context);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall) {
            target.onPartialToolCall(partialToolCall);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
            target.onPartialToolCall(partialToolCall, context);
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall completeToolCall) {
            target.onCompleteToolCall(completeToolCall);
        }

        @Override
        public void onCompleteResponse(ChatResponse response) {
            breaker.onSuccess(elapsedNanos(), TimeUnit.NANOSECONDS);
            target.onCompleteResponse(response);
        }

        @Override
        public void onError(Throwable error) {
            breaker.onError(elapsedNanos(), TimeUnit.NANOSECONDS, error);
            target.onError(error);
        }
    }
}
