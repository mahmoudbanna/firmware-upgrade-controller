package com.example.fwc.redis;

import com.example.fwc.core.EngineLock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * One engine operation at a time across all instances: SET NX with a lease, released only by the
 * holder. The lease is a safety net for a crashed holder; operations take milliseconds, far below it.
 */
@Component
public class RedisEngineLock implements EngineLock {
    private static final Logger log = LoggerFactory.getLogger(RedisEngineLock.class);
    static final String KEY = "fwc:lock";
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Duration MAX_WAIT = Duration.ofSeconds(30);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    public RedisEngineLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Waits up to 30 seconds for the lock, runs {@code operation}, then releases the lock if this
     * call still holds it. Logs a warning if the lease expired during the operation.
     *
     * @throws LockTimeoutException if the lock is not acquired in time, or the wait is interrupted
     */
    @Override
    public <T> T run(Supplier<T> operation) {
        String token = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + MAX_WAIT.toNanos();
        while (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(KEY, token, LEASE))) {
            if (System.nanoTime() > deadline) throw new LockTimeoutException("Engine lock not acquired in " + MAX_WAIT);
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LockTimeoutException("Interrupted while waiting for the engine lock");
            }
        }
        long start = System.nanoTime();
        try {
            return operation.get();
        } finally {
            Long released = redis.execute(RELEASE, List.of(KEY), token);
            if (released == null || released == 0) {
                log.warn("Engine lock lease expired during an operation ({} ms); another instance may have run concurrently",
                        Duration.ofNanos(System.nanoTime() - start).toMillis());
            }
        }
    }

    /** The engine lock could not be acquired. The operation did not run. */
    public static class LockTimeoutException extends RuntimeException {
        LockTimeoutException(String message) {
            super(message);
        }
    }
}
