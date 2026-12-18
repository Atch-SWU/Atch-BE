package com.swu.atch.guestbook;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class GuestbookUploadLimit {
    private final StringRedisTemplate redis;

    // 브라우저별 최근 60초만 남긴 뒤 빈자리를 선점한다. 정각에도 횟수가 초기화되지 않는다.
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local time = redis.call('TIME')
            local now = time[1] * 1000 + math.floor(time[2] / 1000)
            local window = 60000
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window)
            if redis.call('ZCARD', KEYS[1]) >= 5 then
                local oldest = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                return math.ceil((oldest[2] + window - now) / 1000)
            end
            redis.call('ZADD', KEYS[1], now, ARGV[1])
            redis.call('PEXPIRE', KEYS[1], window)
            return 0
            """, Long.class);

    record Reservation(String key, String member) {}

    Reservation reserve(UUID browserId) {
        var slot = new Reservation("atch:guestbook:uploads:" + browserId, UUID.randomUUID().toString());
        Long seconds = redis.execute(RESERVE, List.of(slot.key()), slot.member());
        if (seconds == null) throw GuestbookException.unavailable();
        if (seconds > 0) throw new Exceeded(seconds);
        return slot;
    }

    void release(Reservation slot) {
        redis.opsForZSet().remove(slot.key(), slot.member());
    }

    static class Exceeded extends RuntimeException {
        final long retryAfter;

        Exceeded(long retryAfter) {
            super("방명록은 1분에 5개까지 저장할 수 있어요.");
            this.retryAfter = retryAfter;
        }
    }
}
