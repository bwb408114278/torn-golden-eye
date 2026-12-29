package pn.torn.goldeneye.configuration.ratelimit;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.function.Supplier;

/**
 * Torn API 请求优先级上下文
 * <p>
 * 使用 ThreadLocal 承载当前线程的临时优先级，供实时消息处理器在交互命令执行期间提升为高优先级；
 * 执行结束必须在 finally 中恢复，避免线程池或虚拟线程复用时优先级污染。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TornApiPriorityContext {
    private static final ThreadLocal<TornApiRequestPriority> CURRENT_PRIORITY = new ThreadLocal<>();

    /**
     * 获取当前线程的请求优先级。
     *
     * @return 当前优先级，未显式提升时返回普通优先级
     */
    public static TornApiRequestPriority current() {
        TornApiRequestPriority priority = CURRENT_PRIORITY.get();
        return priority == null ? TornApiRequestPriority.NORMAL : priority;
    }

    /**
     * 以高优先级执行给定动作，执行完成后恢复调用前的优先级状态。
     *
     * @param supplier 需要以高优先级执行的动作
     * @param <T>      返回值类型
     * @return 动作返回值
     */
    public static <T> T supplyWithHighPriority(Supplier<T> supplier) {
        TornApiRequestPriority previous = CURRENT_PRIORITY.get();
        CURRENT_PRIORITY.set(TornApiRequestPriority.HIGH);
        try {
            return supplier.get();
        } finally {
            if (previous == null) {
                CURRENT_PRIORITY.remove();
            } else {
                CURRENT_PRIORITY.set(previous);
            }
        }
    }
}
