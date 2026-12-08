package com.fms.external;

import com.fms.common.exception.BusinessException;
import java.time.Duration;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 单客户端固定一分钟窗口，Redis 不可用时必须拒绝外部请求。 */
@Component
class ExternalRateLimiter {
    private static final int MAX_REQUESTS_PER_MINUTE = 60;
    private final StringRedisTemplate redisTemplate;

    ExternalRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    void check(String tokenHash) {
        check(tokenHash, 1);
    }

    void check(String tokenHash, int units) {
        if (units <= 0) {
            throw new BusinessException(4804, "外部接口限流计费单位必须为正整数", HttpStatus.BAD_REQUEST);
        }
        String key = "fms:external:rate:" + tokenHash + ":" + (System.currentTimeMillis() / 60_000L);
        try {
            Long count = units == 1
                ? redisTemplate.opsForValue().increment(key)
                : redisTemplate.opsForValue().increment(key, units);
            if (count != null && count == units) {
                redisTemplate.expire(key, Duration.ofMinutes(2));
            }
            if (count == null || count > MAX_REQUESTS_PER_MINUTE) {
                throw new BusinessException(4803, "外部接口请求过于频繁", HttpStatus.TOO_MANY_REQUESTS);
            }
        } catch (RedisConnectionFailureException exception) {
            throw new BusinessException(4802, "外部接口限流服务不可用", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }
}
