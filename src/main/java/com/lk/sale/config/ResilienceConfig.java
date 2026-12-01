package com.lk.sale.config;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.time.Duration;

/**
 * 熔断降级 + 监控指标装配。
 *
 * 熔断策略：滑动窗口 10 次、至少 5 次采样、失败率 50% 触发熔断，
 * 熔断后 30s 转半开，半开放行 3 个探测请求。
 * 被保护对象：同步 ChatModel 与流式 StreamingChatModel（即外部 DashScope LLM 调用）。
 */
@Configuration
@Slf4j
public class ResilienceConfig {

    public static final String CHAT_CB = "llm-chat";
    public static final String STREAM_CB = "llm-stream";

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(50)
                .slowCallRateThreshold(50)
                .slowCallDurationThreshold(Duration.ofSeconds(30))
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(3)
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .enableAutomaticTransitionFromOpenToHalfOpen()
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Bean
    public CircuitBreaker chatCircuitBreaker(CircuitBreakerRegistry registry) {
        return registry.circuitBreaker(CHAT_CB);
    }

    @Bean
    public CircuitBreaker streamingCircuitBreaker(CircuitBreakerRegistry registry) {
        return registry.circuitBreaker(STREAM_CB);
    }

    /**
     * 用熔断装饰器替换自动装配的原始模型。
     * 依赖 starter 自动装配的 Bean 名（openAiChatModel / openAiStreamingChatModel）拿到底层模型，
     * 再包一层熔断器并标记 @Primary，让 AiServices 注入到的是带熔断的模型。
     */
    @Bean
    @Primary
    public ChatModel resilientChatModel(
            @Qualifier("openAiChatModel") ChatModel rawChatModel,
            CircuitBreaker chatCircuitBreaker) {
        log.info("已装配同步 ChatModel 熔断保护 [{}]", chatCircuitBreaker.getName());
        return new CircuitBreakerChatModel(rawChatModel, chatCircuitBreaker);
    }

    @Bean
    @Primary
    public StreamingChatModel resilientStreamingChatModel(
            @Qualifier("openAiStreamingChatModel") StreamingChatModel rawStreamingChatModel,
            CircuitBreaker streamingCircuitBreaker) {
        log.info("已装配流式 StreamingChatModel 熔断保护 [{}]", streamingCircuitBreaker.getName());
        return new CircuitBreakerStreamingChatModel(rawStreamingChatModel, streamingCircuitBreaker);
    }

    /**
     * 把熔断器状态/失败率/被拒次数暴露为 Micrometer 指标（Prometheus 抓取）。
     * 依赖两个熔断器 Bean，保证注册指标时熔断器已创建。
     */
    @Bean
    public MeterBinder circuitBreakerMetrics(CircuitBreaker chatCircuitBreaker,
                                             CircuitBreaker streamingCircuitBreaker) {
        return meterRegistry -> {
            bindBreaker(meterRegistry, chatCircuitBreaker);
            bindBreaker(meterRegistry, streamingCircuitBreaker);
        };
    }

    private void bindBreaker(MeterRegistry registry, CircuitBreaker breaker) {
        String name = breaker.getName();
        Gauge.builder("resilience4j.circuitbreaker.state", breaker, cb -> cb.getState().getOrder())
                .description("熔断器状态 0=CLOSED 1=OPEN 2=HALF_OPEN")
                .tag("name", name)
                .register(registry);
        Gauge.builder("resilience4j.circuitbreaker.failure_rate", breaker, cb -> cb.getMetrics().getFailureRate())
                .description("熔断器失败率(%)")
                .tag("name", name)
                .register(registry);
        Gauge.builder("resilience4j.circuitbreaker.not_permitted_calls", breaker,
                        cb -> (double) cb.getMetrics().getNumberOfNotPermittedCalls())
                .description("熔断器拒绝的调用次数")
                .tag("name", name)
                .register(registry);
    }
}
