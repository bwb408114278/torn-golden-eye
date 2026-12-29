package pn.torn.goldeneye.configuration.ratelimit;

/**
 * Torn API 请求优先级
 * <p>
 * 高优先级请求可使用 IP 滑动窗口的全部安全配额，普通优先级仅可使用预留高优先级配额后的剩余部分。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
public enum TornApiRequestPriority {
    /**
     * 高优先级：股票分钟采集与实时交互命令
     */
    HIGH,
    /**
     * 普通优先级：普通后台任务
     */
    NORMAL
}
