package pn.torn.goldeneye.torn.service.faction.oc.planning.timeline;

/**
 * 时间线多状态搜索的只读技术预算定义。
 *
 * <p>先用单束宽快跑探测，若未得到无过期压力、无截断的完整可行解则升档宽束重试。
 * 超过束宽仅按质量保留Top-K继续推进，不作为搜索预算截断；仅真正触及义务展开总次数上限
 * 才标记{@code searchBudgetExhausted}并映射为{@code UNPROVEN_SEARCH_BUDGET}，保留安全下界语义，
 * 不得解释为已证明不可行或卡死风险；命中情况记录在匿名Shadow日志中。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
public final class OcSearchBudgetLimits {
    /**
     * 单次模拟允许的义务展开总次数上限，超出即视为搜索预算截断。
     */
    public static final int MAX_TASK_EXPANSIONS = 2048;

    /**
     * 每个义务在基础匹配之外保留的替代匹配方案上限（含基础方案在内的候选总数上限）。
     */
    public static final int MAX_MATCH_ALTERNATIVES = 4;

    /**
     * 快跑束宽：单状态贪心推进，用于快速确认无竞争分支的完整可行解。
     */
    public static final int FAST_PATH_BEAM_WIDTH = 1;

    /**
     * 宽搜束宽：快跑未得到无截断的干净可行解时，按质量保留的非支配状态上限。
     */
    public static final int WIDE_BEAM_WIDTH = 8;

    private OcSearchBudgetLimits() {
    }
}
