package com.lk.sale.config;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CircuitBreakerChatModelTest {

    private ChatModel delegate;
    private CircuitBreaker breaker;

    @BeforeEach
    void setUp() {
        delegate = mock(ChatModel.class);
        // 小窗口便于测试：最少 2 次采样、失败率 50% 即熔断
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(50)
                .minimumNumberOfCalls(2)
                .slidingWindowSize(4)
                .waitDurationInOpenState(Duration.ofSeconds(60))
                .permittedNumberOfCallsInHalfOpenState(1)
                .build();
        breaker = CircuitBreakerRegistry.of(config).circuitBreaker("test-cb");
    }

    private ChatRequest req() {
        return ChatRequest.builder().messages(List.of(UserMessage.from("hello"))).build();
    }

    private ChatResponse okResponse() {
        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
    }

    @Test
    void 熔断关闭时正常透传底层模型() {
        CircuitBreakerChatModel model = new CircuitBreakerChatModel(delegate, breaker);
        when(delegate.doChat(any())).thenReturn(okResponse());

        ChatResponse resp = model.doChat(req());

        assertEquals("ok", resp.aiMessage().text());
        verify(delegate).doChat(any());
    }

    @Test
    void 熔断开启时返回降级文案且不调用底层模型() {
        CircuitBreakerChatModel model = new CircuitBreakerChatModel(delegate, breaker);
        breaker.transitionToOpenState();

        ChatResponse resp = model.doChat(req());

        assertTrue(resp.aiMessage().text().contains("熔断"));
        verify(delegate, never()).doChat(any());
    }

    @Test
    void 连续失败触发熔断后直接降级() {
        CircuitBreakerChatModel model = new CircuitBreakerChatModel(delegate, breaker);
        when(delegate.doChat(any())).thenThrow(new RuntimeException("LLM 不可用"));

        // 两次失败后失败率 100% >= 50%，触发熔断
        assertThrows(RuntimeException.class, () -> model.doChat(req()));
        assertThrows(RuntimeException.class, () -> model.doChat(req()));
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

        // 熔断开启后不再调用底层模型，直接降级
        ChatResponse resp = model.doChat(req());
        assertTrue(resp.aiMessage().text().contains("熔断"));
        verify(delegate, times(2)).doChat(any());
    }
}
