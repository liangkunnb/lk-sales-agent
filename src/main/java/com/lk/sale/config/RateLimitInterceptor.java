package com.lk.sale.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.util.List;

/**
 * 基于 Redis 的固定窗口限流（原子 Lua：INCR + 首次 EXPIRE）。
 *
 * 保护高成本的 LLM 对话端点（/agent/chat、/agent/chat/stream），
 * 按「登录 token 或客户端 IP」+ 请求路径 计数。Redis 异常时 fail-open（放行）。
 */
@Component
@Slf4j
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final DefaultRedisScript<Long> INCR_SCRIPT = new DefaultRedisScript<>();

    static {
        INCR_SCRIPT.setScriptText(
                "local c = redis.call('INCR', KEYS[1])\n" +
                "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end\n" +
                "return c");
        INCR_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redisTemplate;

    @Value("${rate-limit.enabled:true}")
    private boolean enabled;

    @Value("${rate-limit.requests:30}")
    private long maxRequests;

    @Value("${rate-limit.seconds:60}")
    private long windowSeconds;

    public RateLimitInterceptor(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!enabled) {
            return true;
        }

        String token = request.getHeader("Authorization");
        String client = (token != null && !token.isBlank())
                ? "t:" + token
                : "ip:" + request.getRemoteAddr();
        String key = "rl:" + client + ":" + request.getRequestURI();

        Long count;
        try {
            count = redisTemplate.execute(INCR_SCRIPT, List.of(key), String.valueOf(windowSeconds));
        } catch (Exception e) {
            log.warn("限流 Redis 异常，放行：{}", e.getMessage());
            return true; // fail-open，避免 Redis 抖动导致服务不可用
        }

        if (count != null && count > maxRequests) {
            log.warn("触发限流：client={}, uri={}, count={}", client, request.getRequestURI(), count);
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":429,\"message\":\"请求过于频繁，请稍后再试\"}");
            return false;
        }
        return true;
    }
}
