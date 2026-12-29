package pn.torn.goldeneye.configuration.ratelimit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.constants.torn.TornConstants;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Torn API 双层 60 秒滑动窗口限流器
 * <p>
 * IP 级全局窗口安全上限 {@link TornConstants#API_RATE_LIMIT_IP_MAX}，其中普通优先级最多使用
 * {@link TornConstants#API_RATE_LIMIT_IP_NORMAL_MAX}，剩余配额预留给高优先级请求；
 * 单 Key 级窗口安全上限 {@link TornConstants#API_RATE_LIMIT_KEY_MAX}。等待在锁外完成，
 * 失败返回 false 且不记账，由调用方按自身预算决定是否放弃。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@Component
public class TornApiRateLimiter {
    private static final long WINDOW_NANOS =
            TimeUnit.MILLISECONDS.toNanos(TornConstants.API_RATE_LIMIT_WINDOW_MS);

    private final LongSupplier nanoClock;
    private final Sleeper sleeper;
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * IP 维度请求时间戳窗口（纳秒），仅在锁内访问
     */
    private final Deque<Long> ipTimestamps = new ArrayDeque<>();
    /**
     * Key 标识到请求时间戳窗口的映射，仅在锁内访问
     */
    private final Map<String, Deque<Long>> keyTimestamps = new HashMap<>();
    /**
     * 下一次清理不活跃 Key 窗口的时间点（纳秒）
     */
    private long nextSweepAtNanos;

    /**
     * 创建生产可用的限流器，使用系统单调时钟与真实线程睡眠。
     */
    @Autowired
    public TornApiRateLimiter() {
        this(System::nanoTime, TornApiRateLimiter::sleepNanos);
    }

    /**
     * 创建限流器，允许测试注入时钟与等待策略。
     *
     * @param nanoClock 单调递增的纳秒时钟
     * @param sleeper   等待策略
     */
    public TornApiRateLimiter(LongSupplier nanoClock, Sleeper sleeper) {
        this.nanoClock = nanoClock;
        this.sleeper = sleeper;
        this.nextSweepAtNanos = nanoClock.getAsLong() + WINDOW_NANOS;
    }

    /**
     * 尝试获取一次请求配额，必要时在给定最大等待时间内等待配额释放。
     *
     * @param keyIdentifier 单 Key 维度标识，为 null 时仅计入 IP 窗口
     * @param priority      请求优先级
     * @param maxWaitMillis 最大等待毫秒数，小于 0 时按 0 处理
     * @return true 表示已原子记账并可发起请求；超时或被中断返回 false
     */
    public boolean acquire(String keyIdentifier, TornApiRequestPriority priority, long maxWaitMillis) {
        long boundedWaitMillis = Math.max(0L, maxWaitMillis);
        long now = nanoClock.getAsLong();
        long deadlineNanos = now + TimeUnit.MILLISECONDS.toNanos(boundedWaitMillis);
        while (true) {
            long waitNanos = tryReserveOrCalculateWait(keyIdentifier, priority);
            if (waitNanos <= 0L) {
                return true;
            }
            long remainingNanos = deadlineNanos - nanoClock.getAsLong();
            if (remainingNanos <= 0L) {
                return false;
            }
            if (!awaitWait(Math.min(waitNanos, remainingNanos))) {
                return false;
            }
        }
    }

    /**
     * 查询近 60 秒 IP 窗口内的请求数。
     *
     * @return 近 60 秒已记账的 IP 请求数
     */
    public int getRecentIpUsage() {
        lock.lock();
        try {
            long now = nanoClock.getAsLong();
            evictExpired(ipTimestamps, now);
            return ipTimestamps.size();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 查询指定 Key 标识近 60 秒窗口内的请求数。
     *
     * @param keyIdentifier 单 Key 维度标识
     * @return 近 60 秒已记账的请求数，标识为空或不存在时返回 0
     */
    public int getRecentKeyUsage(String keyIdentifier) {
        if (keyIdentifier == null) {
            return 0;
        }
        lock.lock();
        try {
            long now = nanoClock.getAsLong();
            Deque<Long> timestamps = keyTimestamps.get(keyIdentifier);
            if (timestamps == null) {
                return 0;
            }
            evictExpired(timestamps, now);
            if (timestamps.isEmpty()) {
                keyTimestamps.remove(keyIdentifier);
                return 0;
            }
            return timestamps.size();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 判断指定 Key 标识是否仍可立即获取单 Key 配额。
     *
     * @param keyIdentifier 单 Key 维度标识
     * @return true 表示近 60 秒请求数未达单 Key 上限
     */
    public boolean isKeyAvailable(String keyIdentifier) {
        return keyIdentifier == null
                || getRecentKeyUsage(keyIdentifier) < TornConstants.API_RATE_LIMIT_KEY_MAX;
    }

    /**
     * 解析 Key 维度标识：优先 userId，其次 keyId，最后为原始 Key 的 SHA-256 摘要，不暴露明文 Key。
     *
     * @param userId 用户ID
     * @param keyId  Key记录ID
     * @param apiKey 原始 API Key
     * @return 稳定的 Key 维度标识，均缺失时返回 null
     */
    public static String resolveKeyIdentifier(Long userId, Long keyId, String apiKey) {
        if (userId != null) {
            return "u:" + userId;
        }
        if (keyId != null) {
            return "k:" + keyId;
        }
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        return "h:" + sha256Hex(apiKey);
    }

    /**
     * 在锁内清理过期时间戳，满足双层窗口时原子记账，否则计算还需等待的纳秒数。
     *
     * @param keyIdentifier Key 维度标识
     * @param priority      请求优先级
     * @return 0 表示已成功记账；大于 0 表示需要等待的纳秒数
     */
    private long tryReserveOrCalculateWait(String keyIdentifier, TornApiRequestPriority priority) {
        lock.lock();
        try {
            long now = nanoClock.getAsLong();
            evictExpired(ipTimestamps, now);
            sweepInactiveKeysIfDue(now);
            int ipLimit = priority == TornApiRequestPriority.HIGH
                    ? TornConstants.API_RATE_LIMIT_IP_MAX
                    : TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX;
            Deque<Long> keyQueue = keyIdentifier == null ? null : keyTimestamps.get(keyIdentifier);
            if (keyQueue != null) {
                evictExpired(keyQueue, now);
                if (keyQueue.isEmpty()) {
                    keyTimestamps.remove(keyIdentifier);
                    keyQueue = null;
                }
            }
            long waitNanos = waitNanosForLimit(ipTimestamps, ipLimit, now);
            if (waitNanos <= 0L && keyQueue != null) {
                waitNanos = waitNanosForLimit(keyQueue, TornConstants.API_RATE_LIMIT_KEY_MAX, now);
            }
            if (waitNanos <= 0L) {
                ipTimestamps.addLast(now);
                if (keyIdentifier != null) {
                    keyTimestamps.computeIfAbsent(keyIdentifier, key -> new ArrayDeque<>()).addLast(now);
                }
                return 0L;
            }
            return waitNanos;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 等待指定纳秒数，被中断时恢复中断标记并返回 false。
     *
     * @param nanos 等待纳秒数
     * @return true 表示等待正常返回
     */
    private boolean awaitWait(long nanos) {
        try {
            sleeper.sleep(nanos);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 清理超过滑动窗口的旧时间戳。
     *
     * @param timestamps 时间戳双端队列
     * @param now        当前纳秒时间
     */
    private static void evictExpired(Deque<Long> timestamps, long now) {
        while (!timestamps.isEmpty() && now - timestamps.peekFirst() >= WINDOW_NANOS) {
            timestamps.pollFirst();
        }
    }

    /**
     * 计算窗口达到上限时还需等待的纳秒数，未达上限返回 0。
     *
     * @param timestamps 当前窗口时间戳队列
     * @param limit      窗口上限
     * @param now        当前纳秒时间
     * @return 需要等待的纳秒数
     */
    private static long waitNanosForLimit(Deque<Long> timestamps, int limit, long now) {
        if (timestamps.size() < limit) {
            return 0L;
        }
        int skip = timestamps.size() - limit;
        Iterator<Long> iterator = timestamps.iterator();
        long releaseTimestamp = 0L;
        for (int i = 0; i <= skip; i++) {
            releaseTimestamp = iterator.next();
        }
        return Math.max(0L, releaseTimestamp + WINDOW_NANOS - now);
    }

    /**
     * 每个滑动窗口周期惰性清理一次长期不活跃的 Key 窗口，防止内存泄漏。
     *
     * @param now 当前纳秒时间
     */
    private void sweepInactiveKeysIfDue(long now) {
        if (now - nextSweepAtNanos < 0L) {
            return;
        }
        Iterator<Map.Entry<String, Deque<Long>>> iterator = keyTimestamps.entrySet().iterator();
        while (iterator.hasNext()) {
            Deque<Long> timestamps = iterator.next().getValue();
            evictExpired(timestamps, now);
            if (timestamps.isEmpty()) {
                iterator.remove();
            }
        }
        nextSweepAtNanos = now + WINDOW_NANOS;
    }

    /**
     * 计算原始 Key 的 SHA-256 十六进制摘要，用于无 userId/keyId 时的稳定标识。
     *
     * @param value 原始 Key
     * @return 十六进制摘要
     */
    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前JDK不支持SHA-256", e);
        }
    }

    /**
     * 使用线程睡眠等待指定纳秒数，配合虚拟线程时可正常挂起。
     *
     * @param nanos 等待纳秒数
     * @throws InterruptedException 等待被中断时抛出
     */
    private static void sleepNanos(long nanos) throws InterruptedException {
        if (nanos <= 0L) {
            return;
        }
        long millis = nanos / 1_000_000L;
        int nanosPart = (int) (nanos % 1_000_000L);
        Thread.sleep(millis, nanosPart);
    }

    /**
     * 等待策略，测试可注入推进虚拟时钟的实现避免真实睡眠。
     */
    @FunctionalInterface
    public interface Sleeper {
        /**
         * 等待指定纳秒数。
         *
         * @param nanos 等待纳秒数
         * @throws InterruptedException 等待被中断时抛出
         */
        void sleep(long nanos) throws InterruptedException;
    }
}
