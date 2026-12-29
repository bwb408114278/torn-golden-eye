package pn.torn.goldeneye.torn.service.faction.oc.planning.timeline;

import pn.torn.goldeneye.torn.model.faction.crime.planning.*;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineBranchExpander.SearchBranch;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineSimulationResultFactory.SearchProgress;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineTaskOrder.Task;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * 有限事件时间线事件推进器。按义务层级和期限顺序推进单个随机组合的完整时间线。
 *
 * <p>处理顺序：先确保已投入OC和已启动链义务，再处理计划内无人OC，最后处理本轮随机结果；
 * 链节点完成后按真实完成时间生成首人期限为完成时间后24小时的动态后继义务；
 * 推进过程记录完成释放、停转、恢复和链后继生成事件。</p>
 *
 * <p>本类只保留单次模拟的多状态搜索协调：分支推进、候选生成、结果装配和任务排序
 * 分别委托{@link OcTimelineBranchExpander}、{@link OcTimelineScheduleCandidateFactory}、
 * {@link OcTimelineSimulationResultFactory}和{@link OcTimelineTaskOrder}。
 * 跨事件匹配采用有界多状态搜索：对每个关键事件以不同成员—岗位匹配展开有限的
 * 候选状态，先用单束宽快跑探测，找到无过期压力、未触及展开上限的完整可行解即返回，
 * 否则升档宽束重试；以{@link OcTimelineStatePruner}按剩余义务签名等价、稀缺岗位覆盖等维度做严格支配剪枝，
 * 超束宽按质量保留Top-K继续推进而不中止整次模拟；仅真正触及
 * {@link OcSearchBudgetLimits#MAX_TASK_EXPANSIONS}才标记搜索预算截断，
 * 由上层映射为{@code UNPROVEN_SEARCH_BUDGET}，不得误写为已证明不可行或卡死。
 * 纯内存对象，不访问数据库、HTTP或Redis。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
public final class OcTimelineEventScheduler {
    private final OcTimelineStatePruner statePruner = new OcTimelineStatePruner();
    private final OcLiquidityPathVerifier liquidityVerifier = new OcLiquidityPathVerifier();
    private final OcTimelineBranchExpander branchExpander;
    private final OcTimelineSimulationResultFactory resultFactory =
            new OcTimelineSimulationResultFactory(liquidityVerifier);
    private final OcTimelineTaskOrder taskOrder = new OcTimelineTaskOrder();
    private final int maxTaskExpansions;

    /**
     * 创建使用默认搜索预算的时间线事件推进器。
     */
    public OcTimelineEventScheduler() {
        this(OcSearchBudgetLimits.MAX_TASK_EXPANSIONS);
    }

    /**
     * 创建指定义务展开预算的时间线事件推进器，仅供需要人为缩小搜索预算的测试使用。
     *
     * @param maxTaskExpansions 单次模拟允许的义务展开总次数上限
     */
    public OcTimelineEventScheduler(int maxTaskExpansions) {
        this.maxTaskExpansions = maxTaskExpansions;
        this.branchExpander = new OcTimelineBranchExpander(
                new OcTimelineScheduleCandidateFactory(), taskOrder, liquidityVerifier);
    }

    /**
     * 单个随机组合的完整时间线模拟结果。
     *
     * @param feasible                全部必须承接的义务是否均可完整排程
     * @param deterministicFailure    失败是否由岗位能力、人数的确定性矛盾或流动性连续性证明失败引起
     * @param hardObligationFailed    是否存在已投入义务无法履约
     * @param plannedEmptyExpired     是否存在无法在期限前启动的计划内无人OC
     * @param liquidityProof          匿名流动性证明状态：锚点链、成员占用区间和连续路径判定
     * @param pauses                  停转评估列表
     * @param events                  已发生的时间线事件
     * @param maxNewPause             全部义务中的最大单次主动新增停转时长
     * @param searchBudgetExhausted   多状态搜索是否因状态上限或展开预算截断
     * @param matchAlternativesCapped 本次模拟的替代成员—岗位候选是否达到技术预算上限
     * @param timelineValue           本次模拟的真实时间线价值摘要
     */
    public record SimulationResult(
            boolean feasible,
            boolean deterministicFailure,
            boolean hardObligationFailed,
            boolean plannedEmptyExpired,
            LiquidityProof liquidityProof,
            List<OcPauseAssessment> pauses,
            List<OcTimelineEvent> events,
            Duration maxNewPause,
            boolean searchBudgetExhausted,
            boolean matchAlternativesCapped,
            OcTimelineValueSummary timelineValue) {
    }

    /**
     * 时间线的最小匿名流动性证明状态：当前锚点链、锚点释放资源覆盖的完整义务
     * （成员占用区间）以及贯穿证明窗口的连续完成—释放路径判定。
     * 不包含成员名、岗位或内部排程，不写入对外DTO。
     *
     * @param anchors        已证明完成—释放锚点链，替换标记经成员级验证
     * @param intervals      全部成员占用区间，即锚点资源覆盖的后续完整义务证据
     * @param continuousPath 是否拥有贯穿有限证明窗口的连续完成—释放路径
     */
    public record LiquidityProof(
            List<OcLiquidityAnchor> anchors,
            List<OcMemberInterval> intervals,
            boolean continuousPath) {
    }

    /**
     * 一个条件性随机结果候选根义务及其完整链后继模板。
     *
     * @param obligation 根义务
     * @param successors 根完成后的剩余链节点模板；普通池候选为空
     */
    public record CandidateRoot(
            OcTimelineObligation obligation,
            List<OcTeamDemand> successors) {
    }

    /**
     * 模拟一条完整时间线：事实义务加本轮候选义务，按层级与期限推进。
     *
     * @param request             求解请求
     * @param candidates          本轮条件性随机结果义务；链后继模板挂在根义务上
     * @param allowedPause        单次主动新增停转上限；已启动链节点始终为零
     * @param requirePlannedEmpty 计划内无人OC无法启动时是否判定整体不可行
     * @param proofWindowEnd      有限证明窗口结束时间，约束流动性连续性判定
     * @return 时间线模拟结果
     */
    public SimulationResult simulate(OcRefreshSafetyRequest request,
                                     List<CandidateRoot> candidates,
                                     Duration allowedPause,
                                     boolean requirePlannedEmpty,
                                     LocalDateTime proofWindowEnd) {
        SimulationResult fast = runSimulation(request, candidates, allowedPause,
                requirePlannedEmpty, proofWindowEnd,
                OcSearchBudgetLimits.FAST_PATH_BEAM_WIDTH);
        if (isCleanFeasible(fast)) {
            return fast;
        }
        return runSimulation(request, candidates, allowedPause, requirePlannedEmpty,
                proofWindowEnd, OcSearchBudgetLimits.WIDE_BEAM_WIDTH);
    }

    /**
     * 判断快跑结果是否可直接返回：单束宽贪心已找到完整可行解、未出现计划内无人OC过期，
     * 且未触及展开总次数上限导致的搜索截断；束宽竞争裁剪本身是快跑设计语义，不等同于搜索截断。
     *
     * @param result 快跑结果
     * @return 可直接返回时返回true
     */
    private boolean isCleanFeasible(SimulationResult result) {
        return result.feasible() && !result.plannedEmptyExpired()
                && !result.searchBudgetExhausted();
    }

    /**
     * 以指定束宽运行一次完整多状态时间线模拟。
     *
     * @param request             求解请求
     * @param candidates          本轮条件性随机结果义务
     * @param allowedPause        单次主动新增停转上限
     * @param requirePlannedEmpty 计划内无人OC无法启动时是否判定整体不可行
     * @param proofWindowEnd      有限证明窗口结束时间
     * @param beamWidth           当前束宽
     * @return 模拟结果
     */
    private SimulationResult runSimulation(OcRefreshSafetyRequest request,
                                           List<CandidateRoot> candidates,
                                           Duration allowedPause,
                                           boolean requirePlannedEmpty,
                                           LocalDateTime proofWindowEnd,
                                           int beamWidth) {
        List<Task> initial = new ArrayList<>();
        request.obligations().forEach(obligation -> initial.add(new Task(obligation,
                request.chainSuccessorsByKey().getOrDefault(obligation.key(), List.of()))));
        candidates.forEach(candidate -> initial.add(new Task(candidate.obligation(),
                candidate.successors())));
        initial.sort(taskOrder.taskComparator());
        List<SearchBranch> branches = new ArrayList<>();
        branches.add(new SearchBranch(new OcTimelineState(request), initial, 0, false));
        SearchProgress progress = resultFactory.newProgress(request);
        Map<String, Long> eligibleCountCache = new HashMap<>();
        while (true) {
            SearchBranch complete = branchExpander.pollCompleteBranch(branches, progress,
                    proofWindowEnd);
            if (complete != null) {
                return resultFactory.assembleResult(complete, progress,
                        false, proofWindowEnd);
            }
            if (branches.isEmpty()) {
                return resultFactory.assembleResult(null, progress,
                        false, proofWindowEnd);
            }
            List<SearchBranch> expanded = new ArrayList<>();
            for (SearchBranch branch : branches) {
                if (progress.expansions >= maxTaskExpansions) {
                    return resultFactory.assembleResult(
                            branchExpander.pollCompleteBranch(expanded, progress,
                                    proofWindowEnd),
                            progress, true, proofWindowEnd);
                }
                expanded.addAll(branchExpander.expandBranch(branch, allowedPause,
                        requirePlannedEmpty, progress));
            }
            OcTimelineStatePruner.PruneResult<SearchBranch> pruned = pruneBranches(expanded,
                    request, beamWidth, eligibleCountCache);
            if (pruned.truncated()) {
                progress.beamTrimmed = true;
            }
            branches = pruned.kept();
        }
    }

    /**
     * 用严格支配剪枝和束宽质量裁剪分支集合。支配关系要求剩余义务签名等价，
     * 并保留稀缺岗位覆盖维度，不得仅以成员可用时间合计判定支配；超束宽时保留质量Top-K。
     *
     * @param branches           待裁剪分支集合
     * @param request            求解请求，用于成员可用性维度
     * @param beamWidth          当前束宽
     * @param eligibleCountCache 单次模拟内按岗位门槛缓存的合格可用成员数
     * @return 裁剪结果
     */
    private OcTimelineStatePruner.PruneResult<SearchBranch> pruneBranches(
            List<SearchBranch> branches, OcRefreshSafetyRequest request, int beamWidth,
            Map<String, Long> eligibleCountCache) {
        return statePruner.prune(branches, new OcTimelineStatePruner.DominanceDimensions<>(
                SearchBranch::completedCount,
                branch -> branch.state().anchors().size(),
                branch -> pauseNanos(branch.state()),
                branch -> availabilitySum(branch.state(), request),
                this::remainingObligationSignature,
                branch -> scarceSlotCoverage(branch, request, eligibleCountCache)), beamWidth);
    }

    /**
     * 计算分支的剩余义务稳定签名：按义务键排序拼接。
     *
     * @param branch 搜索分支
     * @return 剩余义务签名
     */
    private String remainingObligationSignature(SearchBranch branch) {
        StringJoiner joiner = new StringJoiner("|");
        branch.remaining().stream().map(task -> task.obligation().key())
                .sorted().forEach(joiner::add);
        return joiner.toString();
    }

    /**
     * 计算分支剩余义务的稀缺岗位覆盖数：全部剩余空缺岗位中可用且合格成员数的最小值。
     *
     * <p>参与规划的成员可用性只分为可用与不可证明（整窗不可用），后者在单次模拟中
     * 始终不可用，前者始终可被计入覆盖数；因此合格可用成员数只依赖求解请求与岗位门槛，
     * 与具体分支状态无关，可按岗位在单次模拟内缓存，避免重复扫描全部成员。</p>
     *
     * @param branch             搜索分支
     * @param request            求解请求
     * @param eligibleCountCache 单次模拟内按岗位门槛缓存的合格可用成员数
     * @return 稀缺岗位覆盖数；无剩余空缺岗位时为最大值
     */
    private long scarceSlotCoverage(SearchBranch branch, OcRefreshSafetyRequest request,
                                    Map<String, Long> eligibleCountCache) {
        long coverage = Long.MAX_VALUE;
        for (Task task : branch.remaining()) {
            OcTeamDemand demand = task.obligation().demand();
            for (OcPlanSlot slot : demand.getVacantSlots()) {
                coverage = Math.min(coverage, eligibleUsableCount(request, demand, slot,
                        eligibleCountCache));
            }
        }
        return coverage;
    }

    /**
     * 统计求解请求中未被判定为不可证明且达到指定岗位门槛的成员数，单次模拟内按岗位缓存。
     *
     * @param request            求解请求
     * @param demand             队伍需求
     * @param slot               空缺岗位
     * @param eligibleCountCache 单次模拟内按岗位门槛缓存的合格可用成员数
     * @return 合格可用成员数
     */
    private long eligibleUsableCount(OcRefreshSafetyRequest request, OcTeamDemand demand,
                                     OcPlanSlot slot, Map<String, Long> eligibleCountCache) {
        String cacheKey = demand.rank() + ":" + demand.ocName() + ":"
                + slot.position() + ":" + slot.requiredPassRate();
        Long cached = eligibleCountCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        long count = request.members().stream()
                .filter(member -> !request.isUnprovableMember(member.userId()))
                .filter(member -> member.getPassRate(demand.rank(), demand.ocName(),
                        slot.position()) >= slot.requiredPassRate())
                .count();
        eligibleCountCache.put(cacheKey, count);
        return count;
    }

    /**
     * 计算状态中全部主动新增停转的纳秒合计。
     *
     * @param state 时间线状态
     * @return 新增停转纳秒合计
     */
    private long pauseNanos(OcTimelineState state) {
        return state.pauses().stream()
                .filter(pause -> !pause.preExistingPause())
                .mapToLong(pause -> pause.newPauseDuration().toNanos())
                .sum();
    }

    /**
     * 计算全部成员可用时间的纪元秒合计，越早可用越优。
     *
     * @param state   时间线状态
     * @param request 求解请求
     * @return 可用时间纪元秒合计
     */
    private long availabilitySum(OcTimelineState state, OcRefreshSafetyRequest request) {
        long sum = 0;
        for (OcMemberCandidate member : request.members()) {
            sum += state.availableAt(member.userId()).toEpochSecond(ZoneOffset.UTC);
        }
        return sum;
    }
}
