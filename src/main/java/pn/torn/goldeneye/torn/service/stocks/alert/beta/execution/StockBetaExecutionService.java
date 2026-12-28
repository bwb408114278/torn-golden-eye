package pn.torn.goldeneye.torn.service.stocks.alert.beta.execution;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockBatchStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockMaturityEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockRiskLevelEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockSlotStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockStrategyFitEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.beta.TornStockBetaDecisionDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockPortfolioSlotDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockVirtualBatchDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockMarketBar15mDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioSlotDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchEntryFields;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.decision.StockBetaDecisionService;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.decision.StockBetaDecisionTypeEnum;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketRoundLoader.RoundSnapshot;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockVirtualBatchAssembler;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * β策略执行服务 - 消费到点的PENDING建仓/换仓决策并原子落地批次与槽位资金。
 * <p>
 * 仅消费 {@code execution_bar_start_time == roundTime} 的 {@code BETA_INITIAL_ENTRY / BETA_SWITCH}
 * 决策;执行桶行情对目标股与换仓原持仓股任一缺失(不可用或价格非正)时Fail-Closed放弃整笔,
 * 决策落FAILED、持仓不动。所有价格来自执行桶15分钟bar的lastPrice。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockBetaExecutionService {
    /**
     * 决策失败原因最大长度(与列宽一致)。
     */
    private static final int MAX_FAILURE_REASON_LENGTH = 256;
    /**
     * 截断后缀。
     */
    private static final String TRUNCATED_SUFFIX = "...";
    /**
     * 新仓入场过期宽限分钟数。
     */
    private static final int ENTRY_STALE_GRACE_MINUTES = 20;
    /**
     * β批次匹配策略JSON文本。
     */
    private static final String MATCHED_STRATEGIES_JSON = "[\"BETA_OU\"]";

    private final TornStockBetaDecisionDAO betaDecisionDao;
    private final TornStockPortfolioSlotDAO slotDao;
    private final TornStockVirtualBatchDAO batchDao;
    private final StockPortfolioService portfolioService;

    /**
     * 消费本轮到点的β建仓/换仓决策。
     *
     * @param roundTime 当前执行桶起点
     * @param snapshot  当前轮次快照(含本轮全部15分钟bar)
     * @return 执行结果;无到点可消费决策时为NONE,行情缺失等失败时为FAILED
     */
    @Transactional(rollbackFor = Exception.class)
    public BetaExecutionResult execute(LocalDateTime roundTime, RoundSnapshot snapshot) {
        Objects.requireNonNull(roundTime, "β执行轮次时间不能为空");
        Objects.requireNonNull(snapshot, "β执行轮次快照不能为空");
        TornStockBetaDecisionDO decision = betaDecisionDao.selectLatestPendingByPortfolio(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        if (!isDueExecutableDecision(decision, roundTime)) {
            return BetaExecutionResult.none();
        }
        String decisionType = decision.getDecisionType();
        if (StockBetaDecisionTypeEnum.BETA_INITIAL_ENTRY.name().equals(decisionType)) {
            return executeInitialEntry(decision, roundTime, snapshot);
        }
        return executeSwitch(decision, roundTime, snapshot);
    }

    /**
     * 判断决策是否为到点可消费的β建仓/换仓PENDING决策。
     *
     * @param decision  β决策
     * @param roundTime 当前执行桶
     * @return 可消费返回true
     */
    private boolean isDueExecutableDecision(TornStockBetaDecisionDO decision, LocalDateTime roundTime) {
        if (decision == null || decision.getId() == null
                || !StockBetaDecisionService.STATUS_PENDING.equals(decision.getExecutionStatus())
                || !roundTime.equals(decision.getExecutionBarStartTime())) {
            return false;
        }
        String type = decision.getDecisionType();
        return StockBetaDecisionTypeEnum.BETA_INITIAL_ENTRY.name().equals(type)
                || StockBetaDecisionTypeEnum.BETA_SWITCH.name().equals(type);
    }

    /**
     * 执行初始建仓: 锁定VIP_BETA空槽,按可用资金整数股买入并直接落OPEN批次。
     *
     * @param decision  初始建仓决策
     * @param roundTime 执行桶起点
     * @param snapshot  当前轮次快照
     * @return 执行结果
     */
    private BetaExecutionResult executeInitialEntry(TornStockBetaDecisionDO decision, LocalDateTime roundTime,
                                                    RoundSnapshot snapshot) {
        if (decision.getSelectedStocksId() == null) {
            return markFailed(decision, "β初始建仓决策缺少目标股");
        }
        TornStockMarketBar15mDO buyBar = findUsableExecutionBar(snapshot, decision.getSelectedStocksId(), roundTime);
        if (buyBar == null || isBlank(buyBar.getStocksShortname())) {
            return markFailed(decision, "执行桶目标行情缺失或不可用: stocksId=" + decision.getSelectedStocksId());
        }
        List<TornStockPortfolioSlotDO> slots = slotDao.selectAllByPortfolioCodeForUpdate(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        if (slots.size() != 1) {
            return markFailed(decision, "VIP_BETA槽位数量异常: " + slots.size());
        }
        TornStockPortfolioSlotDO slot = slots.getFirst();
        List<TornStockVirtualBatchDO> activeBatches = batchDao.selectActiveAlphaBatchesForUpdate(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        if (!activeBatches.isEmpty()) {
            return markFailed(decision, "初始建仓前已存在VIP_BETA活跃批次: " + activeBatches.size());
        }
        String slotFailure = validateEmptySlot(slot);
        if (slotFailure != null) {
            return markFailed(decision, slotFailure);
        }
        long quantity = StockPortfolioService.calculateQuantity(slot.getAvailableCash(), buyBar.getLastPrice());
        if (quantity <= 0) {
            return markFailed(decision, "VIP_BETA槽位可用资金不足买入一股");
        }
        TornStockVirtualBatchDO persisted = openPosition(decision, slot, buyBar, roundTime);
        markDecisionExecuted(decision, persisted.getId());
        return new BetaExecutionResult(BetaExecutionResult.ResultType.INITIAL_ENTRY, List.of(),
                null, persisted, decision.getId(), false);
    }

    /**
     * 执行原子换仓: 先按执行桶价格结算原仓(CLOSED_ROTATION/BETA_REBALANCE),再以回笼全部可用
     * 资金买入新仓并绑定同一VIP_BETA槽位。
     *
     * @param decision  换仓决策
     * @param roundTime 执行桶起点
     * @param snapshot  当前轮次快照
     * @return 执行结果
     */
    private BetaExecutionResult executeSwitch(TornStockBetaDecisionDO decision, LocalDateTime roundTime,
                                              RoundSnapshot snapshot) {
        String validationFailure = validateSwitchDecision(decision);
        if (validationFailure != null) {
            return markFailed(decision, validationFailure);
        }
        TornStockMarketBar15mDO buyBar = findUsableExecutionBar(snapshot, decision.getSelectedStocksId(), roundTime);
        TornStockMarketBar15mDO sellBar = findUsableExecutionBar(snapshot, decision.getCurrentStocksId(), roundTime);
        if (buyBar == null || sellBar == null || isBlank(buyBar.getStocksShortname())) {
            return markFailed(decision, "执行桶行情缺失或不可用: sellStocksId=" + decision.getCurrentStocksId()
                    + ", buyStocksId=" + decision.getSelectedStocksId());
        }
        List<TornStockPortfolioSlotDO> slots = slotDao.selectAllByPortfolioCodeForUpdate(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        if (slots.size() != 1) {
            return markFailed(decision, "VIP_BETA槽位数量异常: " + slots.size());
        }
        TornStockPortfolioSlotDO slot = slots.getFirst();
        List<TornStockVirtualBatchDO> activeBatches = batchDao.selectActiveAlphaBatchesForUpdate(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        String positionFailure = validateCurrentPosition(decision, slot, activeBatches);
        if (positionFailure != null) {
            return markFailed(decision, positionFailure);
        }
        TornStockVirtualBatchDO current = activeBatches.getFirst();
        settlementBefore(current, roundTime, decision);
        BigDecimal sellProceeds = portfolioService.settleSlotBacked(current, slot, sellBar.getLastPrice(),
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        current.setSellProceeds(sellProceeds);
        current.setNetReturn(StockPortfolioService.calculateNetReturn(
                current.getEntryReferencePrice(), sellBar.getLastPrice()));
        current.setBatchStatus(StockBatchStatusEnum.CLOSED_ROTATION.getCode());
        current.setExitTime(roundTime);
        current.setExitReferencePrice(sellBar.getLastPrice());
        current.setExitReason(StockBetaRuleDefinition.EXIT_REASON_REBALANCE);
        current.setSellRuleVersion(StockBetaRuleDefinition.SELL_RULE_VERSION);
        if (StockPortfolioService.calculateQuantity(slot.getAvailableCash(), buyBar.getLastPrice()) <= 0) {
            return markFailed(decision, "VIP_BETA换仓回笼资金不足买入新仓");
        }
        // 原仓必须先落库关闭以释放(组合,槽位)活跃唯一键,再插入换仓新仓;两次写入同处一个事务
        batchDao.updateById(current);
        TornStockVirtualBatchDO replacement = openPosition(decision, slot, buyBar, roundTime);
        markDecisionExecuted(decision, replacement.getId());
        return new BetaExecutionResult(BetaExecutionResult.ResultType.REBALANCE, List.of(),
                current, replacement, decision.getId(), false);
    }

    /**
     * 校验换仓决策的静态字段完整性。
     *
     * @param decision 换仓决策
     * @return 失败原因;合法返回null
     */
    private String validateSwitchDecision(TornStockBetaDecisionDO decision) {
        if (decision.getSelectedStocksId() == null || decision.getCurrentBatchId() == null
                || decision.getCurrentStocksId() == null
                || decision.getSelectedStocksId().equals(decision.getCurrentStocksId())) {
            return "换仓决策缺少原仓或目标股";
        }
        return null;
    }

    /**
     * 校验换仓前当前持仓、槽位绑定与活跃批次一致性。
     *
     * @param decision      换仓决策
     * @param slot          VIP_BETA槽位
     * @param activeBatches VIP_BETA活跃批次
     * @return 失败原因;一致返回null
     */
    private String validateCurrentPosition(TornStockBetaDecisionDO decision, TornStockPortfolioSlotDO slot,
                                           List<TornStockVirtualBatchDO> activeBatches) {
        if (activeBatches.size() != 1) {
            return "VIP_BETA活跃批次数量异常: " + activeBatches.size();
        }
        TornStockVirtualBatchDO current = activeBatches.getFirst();
        if (!StockBatchStatusEnum.OPEN.getCode().equals(current.getBatchStatus())
                || !Objects.equals(decision.getCurrentBatchId(), current.getId())
                || !Objects.equals(decision.getCurrentStocksId(), current.getStocksId())) {
            return "VIP_BETA当前OPEN持仓与决策不一致";
        }
        if (!StockSlotStatusEnum.OCCUPIED.getCode().equals(slot.getSlotStatus())
                || !Objects.equals(slot.getCurrentBatchId(), current.getId())) {
            return "VIP_BETA槽位与当前持仓不一致";
        }
        return null;
    }

    /**
     * 结算前写入退出信号与预期退出bar时间。
     *
     * @param current   当前持仓批次
     * @param roundTime 执行桶起点
     * @param decision  换仓决策
     */
    private void settlementBefore(TornStockVirtualBatchDO current, LocalDateTime roundTime,
                                  TornStockBetaDecisionDO decision) {
        current.setExitSignalTime(decision.getDecisionBarStartTime());
        current.setExpectedExitBarTime(roundTime);
    }

    /**
     * 以槽位当前全部可用资金建立β OPEN批次并占用槽位(初始建仓、换仓新仓与切流首单共用)。
     * <p>
     * 调用方须已锁定槽位并确认其为空仓可用状态(availableCash为本次拟投入的全部现金,
     * reservedCash为0、currentBatchId为空)。本方法负责: 整数股计算、OPEN批次落库、
     * reserveSlot+occupySlot资金守恒占用槽位并回写槽位。
     *
     * @param decision  β决策(初始建仓/换仓/切流)
     * @param slot      目标VIP_BETA槽位
     * @param buyBar    执行桶目标股可用行情
     * @param roundTime 执行桶起点
     * @return 已持久化β批次(含主键)
     */
    TornStockVirtualBatchDO openPosition(TornStockBetaDecisionDO decision, TornStockPortfolioSlotDO slot,
                                         TornStockMarketBar15mDO buyBar, LocalDateTime roundTime) {
        BigDecimal cash = slot.getAvailableCash();
        BigDecimal buyPrice = buyBar.getLastPrice();
        long quantity = StockPortfolioService.calculateQuantity(cash, buyPrice);
        if (quantity <= 0) {
            throw new IllegalStateException("β槽位可用资金不足买入一股: availableCash=" + cash + ", price=" + buyPrice);
        }
        String batchNo = buildBatchNo(decision);
        TornStockVirtualBatchDO batch = buildOpenBatch(decision, slot, buyBar, roundTime, buyPrice, cash, quantity);
        if (batchDao.insertIgnoreConflict(batch) != 1) {
            throw new IllegalStateException("β批次插入冲突: batchNo=" + batchNo);
        }
        TornStockVirtualBatchDO persisted = batchDao.selectByBatchNoForUpdate(batchNo);
        if (persisted == null || persisted.getId() == null) {
            throw new IllegalStateException("β批次插入后无法读取有效ID: batchNo=" + batchNo);
        }
        portfolioService.reserveSlot(slot, cash, persisted.getId());
        portfolioService.occupySlot(slot, quantity, buyPrice, persisted.getId());
        slotDao.updateById(slot);
        log.info("β批次建仓完成: batchNo={}, stocksId={}, quantity={}, buyPrice={}, investedCash={}, remainingCash={}, slotNo={}",
                persisted.getBatchNo(), persisted.getStocksId(), persisted.getQuantity(), buyPrice,
                persisted.getInvestedCash(), persisted.getRemainingCash(), slot.getSlotNo());
        return persisted;
    }

    /**
     * 构建直接成交为OPEN状态的β批次。
     *
     * @param decision  β决策
     * @param slot      目标槽位
     * @param buyBar    目标股执行桶行情
     * @param roundTime 执行桶起点
     * @param buyPrice  买入价
     * @param cash      投入前槽位全部可用资金
     * @param quantity  整数股数
     * @return 未持久化的β OPEN批次
     */
    private TornStockVirtualBatchDO buildOpenBatch(TornStockBetaDecisionDO decision, TornStockPortfolioSlotDO slot,
                                                   TornStockMarketBar15mDO buyBar, LocalDateTime roundTime,
                                                   BigDecimal buyPrice, BigDecimal cash, long quantity) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setBatchNo(buildBatchNo(decision));
        StockBetaBatchIdentity.applyBetaIdentity(batch);
        batch.setStocksId(decision.getSelectedStocksId());
        batch.setStocksShortname(buyBar.getStocksShortname());
        batch.setMatchedStrategies(MATCHED_STRATEGIES_JSON);
        batch.setQualityScore(BigDecimal.ZERO);
        batch.setBatchStatus(StockBatchStatusEnum.ENTRY_PENDING.getCode());
        batch.setSignalEventId(null);
        batch.setAlphaDecisionId(null);
        batch.setSlotId(slot.getId());
        batch.setSlotNo(slot.getSlotNo());
        batch.setSignalTime(decision.getDecisionBarStartTime());
        batch.setSignalReferencePrice(decision.getSignalReferencePrice());
        batch.setExpectedEntryBarTime(roundTime);
        batch.setEntryStaleAt(roundTime.plusMinutes(ENTRY_STALE_GRACE_MINUTES));
        batch.setStylePrior(StockStrategyFitEnum.ALPHA_NOT_EVALUATED.getCode());
        batch.setStyleMaturity(StockMaturityEnum.ALPHA_NOT_EVALUATED.getCode());
        batch.setRiskLevel(StockRiskLevelEnum.ALPHA_NOT_EVALUATED.getCode());
        batch.setStyleEffectiveMonth(roundTime.toLocalDate().withDayOfMonth(1));
        batch.setStyleRuleVersion(StockBetaRuleDefinition.STYLE_RULE_VERSION);
        batch.setRiskRuleVersion(StockBetaRuleDefinition.RISK_RULE_VERSION);
        batch.setResetObserved(false);
        TornStockVirtualBatchEntryFields fields = new TornStockVirtualBatchEntryFields();
        fields.setEntryReferencePrice(buyPrice);
        fields.setEntryTime(roundTime);
        fields.setQuantity(quantity);
        fields.setInvestedCash(buyPrice.multiply(BigDecimal.valueOf(quantity)));
        fields.setRemainingCash(cash.subtract(fields.getInvestedCash()));
        StockVirtualBatchAssembler.applyFilledEntryFields(batch, fields);
        return batch;
    }

    /**
     * 生成β建仓唯一批次编号。
     *
     * @param decision β决策
     * @return 唯一批次编号
     */
    private String buildBatchNo(TornStockBetaDecisionDO decision) {
        return "VB-" + decision.getId() + "-" + decision.getSelectedStocksId();
    }

    /**
     * 标记决策EXECUTED并校验受影响行数(失败抛异常回滚整个事务)。
     *
     * @param decision β决策
     * @param batchId  执行生成的批次ID
     */
    private void markDecisionExecuted(TornStockBetaDecisionDO decision, Long batchId) {
        int updated = betaDecisionDao.markExecuted(decision.getId(), batchId);
        if (updated != 1) {
            throw new IllegalStateException("β决策EXECUTED流转失败: decisionId=" + decision.getId());
        }
    }

    /**
     * 标记决策FAILED并返回失败结果(持仓不动、不抛异常)。
     *
     * @param decision β决策
     * @param reason   失败原因
     * @return FAILED执行结果
     */
    BetaExecutionResult markFailed(TornStockBetaDecisionDO decision, String reason) {
        String failureReason = truncateReason(reason);
        log.error("β决策执行失败,放弃整笔且持仓不动: decisionId={}, decisionType={}, reason={}",
                decision.getId(), decision.getDecisionType(), failureReason);
        int updated = betaDecisionDao.markFailed(decision.getId(), failureReason);
        if (updated != 1) {
            log.error("β决策FAILED状态流转未命中PENDING记录: decisionId={}, updated={}",
                    decision.getId(), updated);
        }
        return BetaExecutionResult.failed(decision.getId());
    }

    /**
     * 校验空仓槽位可用于建仓。
     *
     * @param slot 槽位
     * @return 不可用原因;可用于建仓返回null
     */
    String validateEmptySlot(TornStockPortfolioSlotDO slot) {
        if (slot == null) {
            return "VIP_BETA槽位不存在";
        }
        if (!StockSlotStatusEnum.AVAILABLE.getCode().equals(slot.getSlotStatus())) {
            return "VIP_BETA槽位状态非AVAILABLE: " + slot.getSlotStatus();
        }
        if (slot.getCurrentBatchId() != null) {
            return "VIP_BETA槽位仍绑定批次: " + slot.getCurrentBatchId();
        }
        BigDecimal reservedCash = slot.getReservedCash();
        if (reservedCash != null && reservedCash.signum() != 0) {
            return "VIP_BETA槽位存在预留资金: " + reservedCash;
        }
        if (slot.getAvailableCash() == null || slot.getAvailableCash().signum() <= 0) {
            return "VIP_BETA槽位可用资金缺失或非正";
        }
        return null;
    }

    /**
     * 在轮次快照中查找执行桶 {@code roundTime} 上某股票的可用正价行情。
     *
     * @param snapshot  当前轮次快照
     * @param stocksId  股票ID
     * @param roundTime 执行桶起点
     * @return 满足 barStartTime=roundTime、usable=true且lastPrice&gt;0的bar;否则null
     */
    TornStockMarketBar15mDO findUsableExecutionBar(RoundSnapshot snapshot, Integer stocksId,
                                                    LocalDateTime roundTime) {
        if (snapshot.bars() == null || stocksId == null || roundTime == null) {
            return null;
        }
        for (TornStockMarketBar15mDO bar : snapshot.bars()) {
            if (bar == null || !stocksId.equals(bar.getStocksId())) {
                continue;
            }
            if (roundTime.equals(bar.getBarStartTime())
                    && Boolean.TRUE.equals(bar.getUsable())
                    && bar.getLastPrice() != null && bar.getLastPrice().signum() > 0) {
                return bar;
            }
        }
        return null;
    }

    /**
     * 截断失败原因至列宽上限。
     *
     * @param reason 原始原因
     * @return 截断后的原因
     */
    String truncateReason(String reason) {
        if (reason == null || reason.length() <= MAX_FAILURE_REASON_LENGTH) {
            return reason;
        }
        return reason.substring(0, MAX_FAILURE_REASON_LENGTH - TRUNCATED_SUFFIX.length()) + TRUNCATED_SUFFIX;
    }

    /**
     * 判断字符串是否为空白。
     *
     * @param value 字符串
     * @return null或空白返回true
     */
    boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
