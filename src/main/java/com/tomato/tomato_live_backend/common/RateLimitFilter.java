package com.tomato.tomato_live_backend.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private final StringRedisTemplate redis;
    private final long maxRequestsPerMinute;

    public RateLimitFilter(StringRedisTemplate redis,
                           @Value("${tomato.rate-limit-per-minute:600}") long maxRequestsPerMinute) {
        this.redis = redis;
        this.maxRequestsPerMinute = maxRequestsPerMinute;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/docs")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/api/eval")
                || path.startsWith("/api/payments/webhook");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        long minuteBucket = Instant.now().getEpochSecond() / 60;
        String auth = request.getHeader("Authorization");
        String callerKey = (auth != null && auth.length() > 20)
                ? "tok:" + Integer.toHexString(auth.hashCode())
                : "ip:" + request.getRemoteAddr();
        String redisKey = "ratelimit:" + callerKey + ":" + minuteBucket;

        try {
            Long count = redis.opsForValue().increment(redisKey);
            if (count != null && count == 1) {
                redis.expire(redisKey, Duration.ofSeconds(65));
            }
            long current = count == null ? 0 : count;
            long remaining = Math.max(0, maxRequestsPerMinute - current);
            response.setHeader("X-RateLimit-Limit", String.valueOf(maxRequestsPerMinute));
            response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

            if (current > maxRequestsPerMinute) {
                response.setStatus(429);
                response.setHeader("Retry-After", "60");
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":{\"code\":\"RATE_LIMITED\",\"message\":\"Too many requests, try again shortly\"}}");
                return;
            }
        } catch (Exception ignored) {
            // Fail open if Redis is temporarily unavailable
        }

        filterChain.doFilter(request, response);
    }
}