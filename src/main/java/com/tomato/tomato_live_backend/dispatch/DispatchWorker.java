package com.tomato.tomato_live_backend.dispatch;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@Component
public class DispatchWorker {

    private final StringRedisTemplate redis;
    private final DispatchService dispatchService;

    public DispatchWorker(StringRedisTemplate redis, DispatchService dispatchService) {
        this.redis = redis;
        this.dispatchService = dispatchService;
    }

    @Scheduled(fixedDelay = 100)
    public void pollDispatchQueue() {
        double nowSec = Instant.now().toEpochMilli() / 1000.0;
        Set<String> due = redis.opsForZSet().rangeByScore(DispatchService.DISPATCH_RETRY, 0, nowSec);
        if (due != null && !due.isEmpty()) {
            for (String orderIdStr : due) {
                Long removed = redis.opsForZSet().remove(DispatchService.DISPATCH_RETRY, orderIdStr);
                if (removed != null && removed > 0) {
                    redis.opsForList().rightPush(DispatchService.DISPATCH_QUEUE, orderIdStr);
                }
            }
        }

        for (int i = 0; i < 100; i++) {
            String orderIdStr = redis.opsForList().leftPop(DispatchService.DISPATCH_QUEUE);
            if (orderIdStr == null) break;
            try {
                dispatchService.dispatchOrder(UUID.fromString(orderIdStr));
            } catch (Exception ignored) {
                redis.opsForZSet().add(DispatchService.DISPATCH_RETRY, orderIdStr, nowSec + 1.0);
            }
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void sweepExpiredOffers() {
        dispatchService.expireTimedOutOffers();
    }
}