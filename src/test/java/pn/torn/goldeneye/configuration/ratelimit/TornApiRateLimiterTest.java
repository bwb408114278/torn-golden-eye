package pn.torn.goldeneye.configuration.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.constants.torn.TornConstants;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Torn API 双层滑动窗口限流器测试
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@DisplayName("Torn API 双层滑动窗口限流器测试")
class TornApiRateLimiterTest {
    private static final long WINDOW_NANOS =
            TimeUnit.MILLISECONDS.toNanos(TornConstants.API_RATE_LIMIT_WINDOW_MS);

    private AtomicLong clock;
    private TornApiRateLimiter rateLimiter;

    @BeforeEach
    void setUp() {
        clock = new AtomicLong();
        rateLimiter = new TornApiRateLimiter(clock::get, nanos -> clock.addAndGet(nanos));
    }

    @Test
    @DisplayName("普通IP配额达800后阻塞_滑出60秒窗口后恢复")
    void acquire_normalIpLimitReached_blocksUntilOldestSlidesOut() {
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }
        assertEquals(800, rateLimiter.getRecentIpUsage());
        assertFalse(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));

        clock.set(WINDOW_NANOS - 1L);
        assertFalse(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));

        clock.set(WINDOW_NANOS);
        assertTrue(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        assertEquals(1, rateLimiter.getRecentIpUsage());
    }

    @Test
    @DisplayName("普通配额打满后_HIGH优先级仍可立即使用预留的50个配额")
    void acquire_highPriorityAfterNormalQuotaFull_usesReservedQuotaImmediately() {
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_MAX - TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(rateLimiter.acquire(null, TornApiRequestPriority.HIGH, 0L));
        }

        assertEquals(850, rateLimiter.getRecentIpUsage());
        assertFalse(rateLimiter.acquire(null, TornApiRequestPriority.HIGH, 0L));
        assertFalse(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
    }

    @Test
    @DisplayName("单Key达80上限_同userId共享额度且不同Key互相隔离")
    void acquire_keyLimitReached_sharedByUserIdAndIsolatedBetweenKeys() {
        String firstKey = TornApiRateLimiter.resolveKeyIdentifier(100L, 1L, "secret-key-a");
        String sameUserSecondKey = TornApiRateLimiter.resolveKeyIdentifier(100L, 2L, "secret-key-b");
        String otherUserKey = TornApiRateLimiter.resolveKeyIdentifier(200L, 3L, "secret-key-c");
        assertEquals(firstKey, sameUserSecondKey);

        for (int i = 0; i < TornConstants.API_RATE_LIMIT_KEY_MAX; i++) {
            assertTrue(rateLimiter.acquire(firstKey, TornApiRequestPriority.NORMAL, 0L));
        }

        assertEquals(80, rateLimiter.getRecentKeyUsage(firstKey));
        assertFalse(rateLimiter.acquire(sameUserSecondKey, TornApiRequestPriority.NORMAL, 0L));
        assertFalse(rateLimiter.isKeyAvailable(firstKey));
        assertTrue(rateLimiter.acquire(otherUserKey, TornApiRequestPriority.NORMAL, 0L));
        assertTrue(rateLimiter.isKeyAvailable(otherUserKey));
        assertEquals(1, rateLimiter.getRecentKeyUsage(otherUserKey));
    }

    @Test
    @DisplayName("Key标识优先userId再keyId最后SHA-256摘要且不包含明文")
    void resolveKeyIdentifier_fallbackOrderAndNoPlaintext() {
        assertEquals("u:9", TornApiRateLimiter.resolveKeyIdentifier(9L, 7L, "secret-key"));
        assertEquals("k:7", TornApiRateLimiter.resolveKeyIdentifier(null, 7L, "secret-key"));

        String hashed = TornApiRateLimiter.resolveKeyIdentifier(null, null, "secret-key");
        assertEquals(hashed, TornApiRateLimiter.resolveKeyIdentifier(null, null, "secret-key"));
        assertFalse(hashed.contains("secret-key"));
        assertNotEquals(hashed, TornApiRateLimiter.resolveKeyIdentifier(null, null, "other-secret-key"));
    }

    @Test
    @DisplayName("等待超过最大等待时长_返回false且不记账")
    void acquire_waitExceedsMaxWait_returnsFalseWithoutRecording() {
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }

        assertFalse(rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 1_000L));
        assertEquals(TimeUnit.MILLISECONDS.toNanos(1_000L), clock.get());
        assertEquals(800, rateLimiter.getRecentIpUsage());
    }

    @Test
    @DisplayName("等待被中断_恢复中断标记并返回false")
    void acquire_waitInterrupted_restoresInterruptFlagAndReturnsFalse() {
        TornApiRateLimiter interruptLimiter = new TornApiRateLimiter(clock::get, nanos -> {
            throw new InterruptedException("test interrupt");
        });
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(interruptLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }

        assertFalse(interruptLimiter.acquire(null, TornApiRequestPriority.NORMAL, 60_000L));
        assertTrue(Thread.interrupted());
    }

    @Test
    @DisplayName("多线程并发获取_成功数不超过普通IP上限")
    void acquire_concurrentThreads_neverExceedsNormalIpLimit() throws Exception {
        int threadCount = 16;
        int attemptsPerThread = 60;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        AtomicInteger successCount = new AtomicInteger();
        try {
            List<Callable<Void>> taskList = new ArrayList<>();
            for (int i = 0; i < threadCount; i++) {
                taskList.add(() -> {
                    for (int j = 0; j < attemptsPerThread; j++) {
                        if (rateLimiter.acquire(null, TornApiRequestPriority.NORMAL, 0L)) {
                            successCount.incrementAndGet();
                        }
                    }
                    return null;
                });
            }
            List<Future<Void>> futures = executor.invokeAll(taskList);
            for (Future<Void> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }

        assertEquals(TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX, successCount.get());
        assertEquals(TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX, rateLimiter.getRecentIpUsage());
    }

    @Test
    @DisplayName("Key窗口超过60秒未活跃_惰性清理后使用量归零")
    void keyWindow_inactiveOverWindow_cleanedAfterExpiry() {
        assertTrue(rateLimiter.acquire("u:1", TornApiRequestPriority.NORMAL, 0L));
        assertEquals(1, rateLimiter.getRecentKeyUsage("u:1"));

        clock.set(WINDOW_NANOS + 1L);

        assertEquals(0, rateLimiter.getRecentKeyUsage("u:1"));
        assertTrue(rateLimiter.isKeyAvailable("u:1"));
    }
}
