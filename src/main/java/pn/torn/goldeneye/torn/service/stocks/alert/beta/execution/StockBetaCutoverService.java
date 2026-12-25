package pn.torn.goldeneye.torn.service.stocks.alert.beta.execution;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockBatchStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockSlotStatusEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.beta.TornStockBetaDecisionDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockPortfolioSlotDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockVirtualBatchDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockMarketBar15mDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioSlotDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuntimeGate;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.decision.StockBetaDecisionService;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.decision.StockBetaDecisionTypeEnum;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketRoundLoader.RoundSnapshot;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 元旦α→β原子切流服务 - 单事务内退役α正式与α影子全部槽位/在途仓并开启β首单。
 * <p>
 * 执行前置守卫(任一不满足即Fail-Closed,markFailed且不部分退役):
 * β已启用、α尚未退役、切流时点合法、上一年度α年度结算已SETTLED、执行桶行情齐备、
 * VIP_BETA槽位为空仓可用、α与α影子所有在途仓均为可退役的OPEN/DATA_STALE绑定仓。
 * <p>
 * 资金守恒: 每个在途仓经 {@code portfolioService.retireSlotBacked} 扣费结算后回笼原槽并置RETIRED,
 * 不跨槽调拨;VIP_BETA首单以自有10B槽位资金建立OPEN批次。切流完成后置
 * {@code VIP_STOCK_ALPHA_RETIRED=true}并清除设置缓存。
 * <p>
 * α与α影子槽位/批次若已由轮次事务在快照中加锁,本服务直接变更快照实例以保证同事务最终保存一致;
 * 不在快照中的组合(如影子轨道未启用)自行FOR UPDATE锁定并逐行回写。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockBetaCutoverService {
    /**
     * 失败原因最大长度(与列宽一致)。
     */
    private static final int MAX_FAILURE_REASON_LENGTH = 256;
    /**
     * 截断后缀。
     */
    private static final String TRUNCATED_SUFFIX = "...";
    /**
     * 启用配置值。
     */
    private static final String SETTING_ENABLED_VALUE = "true";

    private final StockBetaRuntimeGate runtimeGate;
    private final TornStockBetaDecisionDAO betaDecisionDao;
    private final TornStockPortfolioSlotDAO slotDao;
    private final TornStockVirtualBatchDAO batchDao;
    private final StockPortfolioService portfolioService;
    private final StockBetaExecutionService executionService;
    private final SysSettingManager sysSettingManager;

    /**
     * 消费本轮到点的BETA_CUTOVER_ENTRY决策并原子执行切流。
     *
     * @param roundTime 当前执行桶起点
     * @param snapshot  当前轮次快照(含本轮全部15分钟bar与已加锁的α/影子槽位批次实例)
     * @return 执行结果;CUTOVER表示切流成功,FAILED表示守卫或行情校验失败且未发生任何退役
     */
    @Transactional(rollbackFor = Exception.class)
    public BetaExecutionResult execute(LocalDateTime roundTime, RoundSnapshot snapshot) {
        Objects.requireNonNull(roundTime, "β切流轮次时间不能为空");
        Objects.requireNonNull(snapshot, "β切流轮次快照不能为空");
        TornStockBetaDecisionDO decision = betaDecisionDao.selectLatestPendingByPortfolio(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        if (!isDueCutoverDecision(decision, roundTime)) {
            return BetaExecutionResult.none();
        }
        String gateFailure = validateRuntimeGates();
        if (gateFailure != null) {
            return markFailed(decision, gateFailure);
        }
        return doCutover(decision, roundTime, snapshot);
    }

    /**
     * 判断决策是否为到点可消费的切流PENDING决策。
     *
     * @param decision  β决策
     * @param roundTime 当前执行桶
     * @return 是BETA_CUTOVER_ENTRY且执行桶等于本轮时返回true
     */
    private boolean isDueCutoverDecision(TornStockBetaDecisionDO decision, LocalDateTime roundTime) {
        return decision != null && decision.getId() != null
                && StockBetaDecisionService.STATUS_PENDING.equals(decision.getExecutionStatus())
                && StockBetaDecisionTypeEnum.BETA_CUTOVER_ENTRY.name().equals(decision.getDecisionType())
                && roundTime.equals(decision.getExecutionBarStartTime());
    }

    /**
     * 再次校验切流运行时守卫(幂等防重与上一年度α结算完成)。
     *
     * @return 失败原因;全部通过返回null
     */
    private String validateRuntimeGates() {
        if (!runtimeGate.isBetaEnabled()) {
            return "β策略未启用";
        }
        if (runtimeGate.isAlphaRetired()) {
            return "α已退役,切流决策作废";
        }
        LocalDateTime cutoverTime = runtimeGate.getCutoverTime();
        if (cutoverTime == null) {
            return "切流时点配置缺失或非法";
        }
        if (!runtimeGate.isPriorYearAlphaSettled(cutoverTime)) {
            return "上一年度α年度结算未完成,阻断切流";
        }
        return null;
    }

    /**
     * 执行切流主体: 先完成全部锁定与校验,全部通过后才落库退役并开β首单。
     *
     * @param decision  切流决策
     * @param roundTime 执行桶起点
     * @param snapshot  当前轮次快照
     * @return 执行结果
     */
    private BetaExecutionResult doCutover(TornStockBetaDecisionDO decision, LocalDateTime roundTime,
                                          RoundSnapshot snapshot) {
        if (decision.getSelectedStocksId() == null) {
            return markFailed(decision, "切流决策缺少β目标股");
        }
        List<TornStockPortfolioSlotDO> alphaSlots = lockedSlots(
                StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, snapshot);
        List<TornStockVirtualBatchDO> alphaBatches = lockedActiveBatches(
                StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, snapshot);
        List<TornStockPortfolioSlotDO> shadowSlots = lockedSlots(
                StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE, snapshot);
        List<TornStockVirtualBatchDO> shadowBatches = lockedActiveBatches(
                StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE, snapshot);
        List<TornStockPortfolioSlotDO> betaSlots = slotDao.selectAllByPortfolioCodeForUpdate(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        List<TornStockVirtualBatchDO> betaBatches = batchDao.selectActiveAlphaBatchesForUpdate(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        String betaPrecondition = validateBetaPrecondition(decision, betaSlots, betaBatches, snapshot, roundTime);
        if (betaPrecondition != null) {
            return markFailed(decision, betaPrecondition);
        }
        List<RetireLeg> legs = new ArrayList<>();
        List<TornStockPortfolioSlotDO> emptySlots = new ArrayList<>();
        String failure = validateRetireable(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE,
                alphaSlots, alphaBatches, snapshot, roundTime, legs, emptySlots);
        if (failure == null) {
            failure = validateRetireable(StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE,
                    shadowSlots, shadowBatches, snapshot, roundTime, legs, emptySlots);
        }
        if (failure != null) {
            return markFailed(decision, failure);
        }
        List<TornStockVirtualBatchDO> retiredBatches = retireAll(legs, emptySlots, roundTime);
        TornStockPortfolioSlotDO betaSlot = betaSlots.getFirst();
        TornStockMarketBar15mDO targetBar = executionService.findUsableExecutionBar(
                snapshot, decision.getSelectedStocksId(), roundTime);
        TornStockVirtualBatchDO betaBatch = executionService.openPosition(decision, betaSlot, targetBar, roundTime);
        markDecisionExecuted(decision, betaBatch.getId());
        sysSettingManager.updateSetting(SettingConstants.KEY_VIP_STOCK_ALPHA_RETIRED, SETTING_ENABLED_VALUE);
        boolean sameStock = retiredBatches.stream()
                .filter(batch -> StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE.equals(batch.getPortfolioCode()))
                .anyMatch(batch -> decision.getSelectedStocksId().equals(batch.getStocksId()));
        log.info("β切流完成: decisionId={}, retiredBatches={}, betaBatchNo={}, betaStocksId={}, sameStockAsAlpha={}",
                decision.getId(), retiredBatches.size(), betaBatch.getBatchNo(), betaBatch.getStocksId(), sameStock);
        return new BetaExecutionResult(BetaExecutionResult.ResultType.CUTOVER, retiredBatches,
                null, betaBatch, decision.getId(), sameStock);
    }

    /**
     * 校验VIP_BETA槽位、目标股执行桶行情与首单购买力。
     *
     * @param decision  切流决策
     * @param betaSlots VIP_BETA槽位
     * @param betaBatches VIP_BETA活跃批次
     * @param snapshot  当前轮次快照
     * @param roundTime 执行桶起点
     * @return 失败原因;通过返回null
     */
    private String validateBetaPrecondition(TornStockBetaDecisionDO decision,
                                            List<TornStockPortfolioSlotDO> betaSlots,
                                            List<TornStockVirtualBatchDO> betaBatches,
                                            RoundSnapshot snapshot, LocalDateTime roundTime) {
        if (betaSlots.size() != 1) {
            return "VIP_BETA槽位数量异常: " + betaSlots.size();
        }
        if (!betaBatches.isEmpty()) {
            return "切流前VIP_BETA已存在活跃批次: " + betaBatches.size();
        }
        String slotFailure = executionService.validateEmptySlot(betaSlots.getFirst());
        if (slotFailure != null) {
            return slotFailure;
        }
        TornStockMarketBar15mDO targetBar = executionService.findUsableExecutionBar(
                snapshot, decision.getSelectedStocksId(), roundTime);
        if (targetBar == null || executionService.isBlank(targetBar.getStocksShortname())) {
            return "切流执行桶β目标行情缺失或不可用: stocksId=" + decision.getSelectedStocksId();
        }
        if (StockPortfolioService.calculateQuantity(
                betaSlots.getFirst().getAvailableCash(), targetBar.getLastPrice()) <= 0) {
            return "VIP_BETA槽位可用资金不足买入一股";
        }
        return null;
    }

    /**
     * 校验指定组合的全部在途仓可退役且执行桶行情齐备,并收集退役腿与空槽。
     * <p>只做校验与收集,不修改任何持久化状态。
     *
     * @param portfolioCode 组合编码(VIP_ALPHA或VIP_ALPHA_SHADOW)
     * @param slots         该组合全部槽位
     * @param activeBatches 该组合全部活跃批次
     * @param snapshot      当前轮次快照
     * @param roundTime     执行桶起点
     * @param legs          退役腿收集器
     * @param emptySlots    空槽收集器
     * @return 失败原因;通过返回null
     */
    private String validateRetireable(String portfolioCode, List<TornStockPortfolioSlotDO> slots,
                                      List<TornStockVirtualBatchDO> activeBatches, RoundSnapshot snapshot,
                                      LocalDateTime roundTime, List<RetireLeg> legs,
                                      List<TornStockPortfolioSlotDO> emptySlots) {
        Map<Long, TornStockPortfolioSlotDO> slotById = indexSlots(slots);
        Set<Long> boundSlotIds = new HashSet<>();
        for (TornStockVirtualBatchDO batch : activeBatches) {
            String failure = validateRetireBatch(portfolioCode, batch, slotById, boundSlotIds,
                    snapshot, roundTime, legs);
            if (failure != null) {
                return failure;
            }
        }
        return collectEmptySlots(portfolioCode, slots, boundSlotIds, emptySlots);
    }

    /**
     * 按主键索引槽位。
     *
     * @param slots 槽位列表
     * @return 槽位ID到槽位的映射
     */
    private Map<Long, TornStockPortfolioSlotDO> indexSlots(List<TornStockPortfolioSlotDO> slots) {
        Map<Long, TornStockPortfolioSlotDO> slotById = new HashMap<>();
        for (TornStockPortfolioSlotDO slot : slots) {
            if (slot != null && slot.getId() != null) {
                slotById.put(slot.getId(), slot);
            }
        }
        return slotById;
    }

    /**
     * 校验单个在途批次可退役以及其槽位账本一致性与行情可用性。
     *
     * @param portfolioCode 组合编码
     * @param batch         在途批次
     * @param slotById      槽位索引
     * @param boundSlotIds  已绑定在途仓的槽位ID集合
     * @param snapshot      当前轮次快照
     * @param roundTime     执行桶起点
     * @param legs          退役腿收集器
     * @return 失败原因;通过返回null
     */
    private String validateRetireBatch(String portfolioCode, TornStockVirtualBatchDO batch,
                                       Map<Long, TornStockPortfolioSlotDO> slotById, Set<Long> boundSlotIds,
                                       RoundSnapshot snapshot, LocalDateTime roundTime,
                                       List<RetireLeg> legs) {
        if (batch == null || batch.getId() == null || batch.getSlotId() == null || batch.getStocksId() == null
                || batch.getQuantity() == null || batch.getQuantity() <= 0
                || batch.getEntryReferencePrice() == null || batch.getEntryReferencePrice().signum() <= 0) {
            return portfolioCode + "在途仓关键字段缺失: batchId=" + (batch == null ? null : batch.getId());
        }
        String batchStatus = batch.getBatchStatus();
        if (!StockBatchStatusEnum.OPEN.getCode().equals(batchStatus)
                && !StockBatchStatusEnum.DATA_STALE.getCode().equals(batchStatus)) {
            return portfolioCode + "存在不可退役的活跃批次: batchNo=" + batch.getBatchNo()
                    + ", status=" + batchStatus;
        }
        TornStockPortfolioSlotDO slot = slotById.get(batch.getSlotId());
        if (slot == null) {
            return portfolioCode + "在途仓槽位不存在: batchNo=" + batch.getBatchNo()
                    + ", slotId=" + batch.getSlotId();
        }
        String slotFailure = validateBoundSlot(batch, slot, boundSlotIds);
        if (slotFailure != null) {
            return portfolioCode + slotFailure;
        }
        TornStockMarketBar15mDO bar = executionService.findUsableExecutionBar(
                snapshot, batch.getStocksId(), roundTime);
        if (bar == null) {
            return portfolioCode + "在途仓执行桶行情缺失或不可用: stocksId=" + batch.getStocksId();
        }
        legs.add(new RetireLeg(batch, slot, bar.getLastPrice()));
        return null;
    }

    /**
     * 校验在途仓槽位的编号、绑定、状态与资金一致性,并登记占用槽位。
     *
     * @param batch        在途批次
     * @param slot         绑定槽位
     * @param boundSlotIds 已绑定在途仓的槽位ID集合
     * @return 失败原因;通过返回null
     */
    private String validateBoundSlot(TornStockVirtualBatchDO batch, TornStockPortfolioSlotDO slot,
                                     Set<Long> boundSlotIds) {
        if (!Objects.equals(slot.getSlotNo(), batch.getSlotNo())) {
            return "槽位编号与在途仓不一致: batchNo=" + batch.getBatchNo();
        }
        if (!Objects.equals(slot.getCurrentBatchId(), batch.getId())) {
            return "槽位绑定批次与在途仓不一致: batchNo=" + batch.getBatchNo();
        }
        String slotStatus = slot.getSlotStatus();
        if (!StockSlotStatusEnum.OCCUPIED.getCode().equals(slotStatus)
                && !StockSlotStatusEnum.STALE.getCode().equals(slotStatus)) {
            return "槽位状态不可退役: slotNo=" + slot.getSlotNo() + ", status=" + slotStatus;
        }
        if (slot.getReservedCash() != null && slot.getReservedCash().signum() != 0) {
            return "槽位存在预留资金: slotNo=" + slot.getSlotNo();
        }
        if (slot.getAvailableCash() == null || batch.getRemainingCash() == null
                || slot.getAvailableCash().compareTo(batch.getRemainingCash()) != 0) {
            return "槽位余款与在途仓余款不一致: slotNo=" + slot.getSlotNo();
        }
        if (!boundSlotIds.add(slot.getId())) {
            return "同一槽位绑定多个在途仓: slotNo=" + slot.getSlotNo();
        }
        return null;
    }

    /**
     * 收集无在途仓的空槽并校验其可置RETIRED。
     *
     * @param portfolioCode 组合编码
     * @param slots         该组合全部槽位
     * @param boundSlotIds  已绑定在途仓的槽位ID集合
     * @param emptySlots    空槽收集器
     * @return 失败原因;通过返回null
     */
    private String collectEmptySlots(String portfolioCode, List<TornStockPortfolioSlotDO> slots,
                                     Set<Long> boundSlotIds, List<TornStockPortfolioSlotDO> emptySlots) {
        for (TornStockPortfolioSlotDO slot : slots) {
            if (slot == null || slot.getId() == null) {
                return portfolioCode + "槽位主键缺失";
            }
            if (slot.getCurrentBatchId() != null) {
                if (!boundSlotIds.contains(slot.getId())) {
                    return portfolioCode + "槽位绑定批次不在活跃清单: slotNo=" + slot.getSlotNo()
                            + ", batchId=" + slot.getCurrentBatchId();
                }
                continue;
            }
            String slotStatus = slot.getSlotStatus();
            boolean statusRetireable = StockSlotStatusEnum.AVAILABLE.getCode().equals(slotStatus)
                    || StockSlotStatusEnum.RETIRED.getCode().equals(slotStatus);
            boolean reservedZero = slot.getReservedCash() == null || slot.getReservedCash().signum() == 0;
            if (!statusRetireable || !reservedZero) {
                return portfolioCode + "空槽状态异常不可退役: slotNo=" + slot.getSlotNo()
                        + ", status=" + slotStatus;
            }
            emptySlots.add(slot);
        }
        return null;
    }

    /**
     * 落库退役全部在途仓与空槽(全部校验已通过,同一事务内原子提交)。
     *
     * @param legs      退役腿
     * @param emptySlots 空槽
     * @param roundTime 执行桶起点
     * @return 被退役的在途批次清单(α在前,α影子在后)
     */
    private List<TornStockVirtualBatchDO> retireAll(List<RetireLeg> legs,
                                                     List<TornStockPortfolioSlotDO> emptySlots,
                                                     LocalDateTime roundTime) {
        List<TornStockVirtualBatchDO> retiredBatches = new ArrayList<>();
        for (RetireLeg leg : legs) {
            leg.batch().setExpectedExitBarTime(roundTime);
            portfolioService.retireSlotBacked(leg.slot(), leg.batch(), leg.exitPrice(), roundTime,
                    StockBetaRuleDefinition.EXIT_REASON_RETIRED);
            batchDao.updateById(leg.batch());
            slotDao.updateById(leg.slot());
            retiredBatches.add(leg.batch());
        }
        for (TornStockPortfolioSlotDO emptySlot : emptySlots) {
            emptySlot.setSlotStatus(StockSlotStatusEnum.RETIRED.getCode());
            slotDao.updateById(emptySlot);
        }
        return retiredBatches;
    }

    /**
     * 获取指定组合全部槽位: 优先使用轮次快照中已加锁的实例,避免同事务两套实例相互覆盖;
     * 快照不含该组合(例如影子轨道未启用)时自行FOR UPDATE锁定。
     *
     * @param portfolioCode 组合编码
     * @param snapshot      当前轮次快照
     * @return 槽位列表
     */
    private List<TornStockPortfolioSlotDO> lockedSlots(String portfolioCode, RoundSnapshot snapshot) {
        List<TornStockPortfolioSlotDO> fromSnapshot = snapshot.slots() == null ? List.of()
                : snapshot.slots().stream()
                .filter(slot -> slot != null && portfolioCode.equals(slot.getPortfolioCode()))
                .toList();
        if (!fromSnapshot.isEmpty()) {
            return fromSnapshot;
        }
        List<TornStockPortfolioSlotDO> locked = slotDao.selectAllByPortfolioCodeForUpdate(portfolioCode);
        return locked == null ? List.of() : locked;
    }

    /**
     * 获取指定组合全部活跃批次: 优先使用轮次快照中已加锁的实例;快照不含时自行FOR UPDATE锁定。
     *
     * @param portfolioCode 组合编码
     * @param snapshot      当前轮次快照
     * @return 活跃批次列表
     */
    private List<TornStockVirtualBatchDO> lockedActiveBatches(String portfolioCode, RoundSnapshot snapshot) {
        List<TornStockVirtualBatchDO> fromSnapshot = snapshot.activeBatches() == null ? List.of()
                : snapshot.activeBatches().stream()
                .filter(batch -> batch != null && portfolioCode.equals(batch.getPortfolioCode()))
                .toList();
        if (!fromSnapshot.isEmpty()) {
            return fromSnapshot;
        }
        List<TornStockVirtualBatchDO> locked = batchDao.selectActiveAlphaBatchesForUpdate(portfolioCode);
        return locked == null ? List.of() : locked;
    }

    /**
     * 标记切流决策EXECUTED并校验受影响行数。
     *
     * @param decision 切流决策
     * @param batchId  新建β批次ID
     */
    private void markDecisionExecuted(TornStockBetaDecisionDO decision, Long batchId) {
        int updated = betaDecisionDao.markExecuted(decision.getId(), batchId);
        if (updated != 1) {
            throw new IllegalStateException("切流决策EXECUTED流转失败: decisionId=" + decision.getId());
        }
    }

    /**
     * 标记切流决策FAILED并返回失败结果(未发生任何退役或建仓)。
     *
     * @param decision 切流决策
     * @param reason   失败原因
     * @return FAILED执行结果
     */
    private BetaExecutionResult markFailed(TornStockBetaDecisionDO decision, String reason) {
        String failureReason = truncate(reason);
        log.error("β切流被阻断,不部分退役: decisionId={}, reason={}", decision.getId(), failureReason);
        int updated = betaDecisionDao.markFailed(decision.getId(), failureReason);
        if (updated != 1) {
            log.error("β切流决策FAILED状态流转未命中PENDING记录: decisionId={}, updated={}",
                    decision.getId(), updated);
        }
        return BetaExecutionResult.failed(decision.getId());
    }

    /**
     * 截断原因至列宽上限。
     *
     * @param reason 原始原因
     * @return 截断后的原因
     */
    private String truncate(String reason) {
        if (reason == null || reason.length() <= MAX_FAILURE_REASON_LENGTH) {
            return reason;
        }
        return reason.substring(0, MAX_FAILURE_REASON_LENGTH - TRUNCATED_SUFFIX.length()) + TRUNCATED_SUFFIX;
    }

    /**
     * 退役腿: 待退役批次、其绑定槽位与执行桶退出价。
     *
     * @param batch     待退役在途批次
     * @param slot      绑定槽位
     * @param exitPrice 执行桶lastPrice
     */
    private record RetireLeg(TornStockVirtualBatchDO batch, TornStockPortfolioSlotDO slot, BigDecimal exitPrice) {
    }
}
