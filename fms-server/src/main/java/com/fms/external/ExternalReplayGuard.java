package com.fms.external;

import com.fms.common.exception.BusinessException;
import java.time.Duration;
import java.time.Instant;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class ExternalReplayGuard {
    private static final Duration NONCE_TTL = Duration.ofMinutes(10);
    private final StringRedisTemplate redisTemplate;

    ExternalReplayGuard(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    boolean consume(String clientId, String nonce, Instant timestamp) {
        String key = "fms:external:nonce:" + ExternalCredentialService.sha256(clientId + "\n" + nonce);
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, "1", NONCE_TTL));
        } catch (RedisConnectionFailureException exception) {
            throw new BusinessException(4802, "外部接口防重放服务不可用", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }
}
