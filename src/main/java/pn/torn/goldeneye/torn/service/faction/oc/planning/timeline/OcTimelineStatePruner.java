package pn.torn.goldeneye.torn.service.faction.oc.planning.timeline;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * 时间线搜索状态裁剪器，是时间线事件推进器多状态搜索的实际引擎组件。
 * 先按已排程数量、锚点、停转、成员可用性、剩余义务签名和稀缺岗位覆盖做严格支配剪枝，
 * 超束宽时再按质量保留Top-K继续推进，不再一撞状态上限就中止整次模拟。
 *
 * <p>支配关系至少要求剩余义务签名等价：签名不同的状态剩余义务不同，
 * 不得仅凭成员可用时间合计相等或聚合指标互相支配，否则会丢弃跨事件连续性信息。
 * 各维度在每个状态上只计算一次并缓存于本次裁剪，避免重复计算稀缺岗位覆盖等高成本维度。
 * 超束宽裁剪返回的{@code truncated}只表示发生束宽竞争调整，不等同于搜索预算截断；
 * 仅触及{@link OcSearchBudgetLimits#MAX_TASK_EXPANSIONS}才由推进器标记
 * {@code UNPROVEN_SEARCH_BUDGET}。剪枝本身不改变已证明安全向量的语义。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
public class OcTimelineStatePruner {

    /**
     * 裁剪结果。
     *
     * @param kept      保留的非支配状态，保持稳定顺序
     * @param truncated 是否因超出束宽按质量裁剪了非支配状态
     * @param <T>       状态类型
     */
    public record PruneResult<T>(List<T> kept, boolean truncated) {
    }

    /**
     * 支配判定的全部维度。数值维度越大越优时以越大为不差，停转以越小为不差；
     * 剩余义务签名必须完全等价才允许支配。
     *
     * @param scheduledCount     已排程义务数量维度
     * @param anchorCount        锚点数量维度
     * @param pauseNanos         新增停转时长纳秒维度
     * @param availabilitySum    成员可用时间合计维度
     * @param remainingSignature 剩余义务稳定签名维度
     * @param scarceSlotCoverage 剩余义务稀缺岗位的可用成员覆盖数维度
     * @param <T>                状态类型
     */
    public record DominanceDimensions<T>(
            ToLongFunction<T> scheduledCount,
            ToLongFunction<T> anchorCount,
            ToLongFunction<T> pauseNanos,
            ToLongFunction<T> availabilitySum,
            Function<T, String> remainingSignature,
            ToLongFunction<T> scarceSlotCoverage) {
    }

    /**
     * 保留非支配状态并在超出束宽时按质量保留Top-K。当且仅当某状态在全部维度不差、
     * 剩余义务签名等价且至少一维更优时支配另一状态；质量顺序为已排程数量降序、
     * 新增停转升序、稀缺岗位覆盖降序、成员可用时间合计升序、锚点数量降序。
     *
     * @param states     当前候选状态列表，按探索顺序排列
     * @param dimensions 支配判定维度
     * @param beamWidth  当前束宽
     * @param <T>        状态类型
     * @return 裁剪结果
     */
    public <T> PruneResult<T> prune(List<T> states, DominanceDimensions<T> dimensions,
                                    int beamWidth) {
        List<EvaluatedState<T>> evaluated = new ArrayList<>(states.size());
        for (T state : states) {
            evaluated.add(new EvaluatedState<>(state,
                    dimensions.scheduledCount().applyAsLong(state),
                    dimensions.anchorCount().applyAsLong(state),
                    dimensions.pauseNanos().applyAsLong(state),
                    dimensions.availabilitySum().applyAsLong(state),
                    dimensions.remainingSignature().apply(state),
                    dimensions.scarceSlotCoverage().applyAsLong(state)));
        }
        List<EvaluatedState<T>> kept = new ArrayList<>();
        for (EvaluatedState<T> state : evaluated) {
            appendIfNotDominated(kept, state);
        }
        if (kept.size() <= beamWidth) {
            return new PruneResult<>(mapStates(kept), false);
        }
        kept.sort(this::compareQuality);
        return new PruneResult<>(mapStates(kept.subList(0, beamWidth)), true);
    }

    /**
     * 提取已评估状态列表中的原始状态。
     *
     * @param evaluated 已评估状态列表
     * @param <T>       状态类型
     * @return 原始状态列表
     */
    private <T> List<T> mapStates(List<EvaluatedState<T>> evaluated) {
        List<T> result = new ArrayList<>(evaluated.size());
        for (EvaluatedState<T> item : evaluated) {
            result.add(item.state());
        }
        return result;
    }

    /**
     * 将状态加入保留集合，并移除被其支配的既有状态。
     *
     * @param kept  保留状态列表
     * @param state 待加入的已评估状态
     * @param <T>   状态类型
     */
    private <T> void appendIfNotDominated(List<EvaluatedState<T>> kept,
                                          EvaluatedState<T> state) {
        boolean dominated = kept.stream().anyMatch(other -> dominates(other, state));
        if (dominated) {
            return;
        }
        kept.removeIf(other -> dominates(state, other));
        kept.add(state);
    }

    /**
     * 判断支配关系：剩余义务签名等价，dominant在全部数值维度不差且至少一维更优。
     *
     * @param dominant 候选支配状态
     * @param other    被比较状态
     * @param <T>      状态类型
     * @return dominant支配other时返回true
     */
    private <T> boolean dominates(EvaluatedState<T> dominant, EvaluatedState<T> other) {
        if (!dominant.remainingSignature().equals(other.remainingSignature())) {
            return false;
        }
        return dominant.scheduledCount() >= other.scheduledCount()
                && dominant.anchorCount() >= other.anchorCount()
                && dominant.pauseNanos() <= other.pauseNanos()
                && dominant.availabilitySum() <= other.availabilitySum()
                && dominant.scarceSlotCoverage() >= other.scarceSlotCoverage()
                && (dominant.scheduledCount() > other.scheduledCount()
                || dominant.anchorCount() > other.anchorCount()
                || dominant.pauseNanos() < other.pauseNanos()
                || dominant.availabilitySum() < other.availabilitySum()
                || dominant.scarceSlotCoverage() > other.scarceSlotCoverage());
    }

    /**
     * 比较两个非支配状态的质量，返回负数表示left更优。
     *
     * @param left  左状态
     * @param right 右状态
     * @param <T>   状态类型
     * @return 质量比较结果
     */
    private <T> int compareQuality(EvaluatedState<T> left, EvaluatedState<T> right) {
        int result = Long.compare(right.scheduledCount(), left.scheduledCount());
        if (result != 0) {
            return result;
        }
        result = Long.compare(left.pauseNanos(), right.pauseNanos());
        if (result != 0) {
            return result;
        }
        result = Long.compare(right.scarceSlotCoverage(), left.scarceSlotCoverage());
        if (result != 0) {
            return result;
        }
        result = Long.compare(left.availabilitySum(), right.availabilitySum());
        if (result != 0) {
            return result;
        }
        return Long.compare(right.anchorCount(), left.anchorCount());
    }

    /**
     * 单个状态在本次裁剪中的预计算维度值。
     *
     * @param state              原始状态
     * @param scheduledCount     已排程义务数量
     * @param anchorCount        锚点数量
     * @param pauseNanos         新增停转纳秒
     * @param availabilitySum    成员可用时间合计
     * @param remainingSignature 剩余义务稳定签名
     * @param scarceSlotCoverage 稀缺岗位覆盖数
     * @param <T>                状态类型
     */
    private record EvaluatedState<T>(
            T state,
            long scheduledCount,
            long anchorCount,
            long pauseNanos,
            long availabilitySum,
            String remainingSignature,
            long scarceSlotCoverage) {
    }
}
