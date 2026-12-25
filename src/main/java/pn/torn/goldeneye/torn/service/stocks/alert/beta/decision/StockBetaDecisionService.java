package pn.torn.goldeneye.torn.service.stocks.alert.beta.decision;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockBatchStatusEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.beta.TornStockBetaDecisionDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockVirtualBatchDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.market.StockBetaHourlyCloseService;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.market.StockBetaHourlyMatrix;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking.StockBetaOuScoreCalculator;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking.StockBetaRankingItem;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;
import pn.torn.goldeneye.utils.JsonUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * β策略决策评估服务 - 按整点小时收盘检查点评估排名、判定目标并幂等落库决策。
 * <p>
 * 决策状态: 建仓/换仓决策落PENDING等待对应执行桶消费; BETA_HOLD落SKIPPED_HOLD(静默);
 * DATA_INSUFFICIENT落FAILED_DATA(Fail-Closed)。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockBetaDecisionService {
    /**
     * 待执行状态。
     */
    public static final String STATUS_PENDING = "PENDING";
    /**
     * 继续持有静默状态。
     */
    public static final String STATUS_SKIPPED_HOLD = "SKIPPED_HOLD";
    /**
     * 数据不足失败状态。
     */
    public static final String STATUS_FAILED_DATA = "FAILED_DATA";
    /**
     * 排名快照保留的候选数量。
     */
    private static final int SNAPSHOT_TOP_N = 5;

    private final TornStockBetaDecisionDAO betaDecisionDao;
    private final TornStockVirtualBatchDAO virtualBatchDao;
    private final StockBetaHourlyCloseService closeService;
    private final StockBetaOuScoreCalculator scoreCalculator;
    private final StockBetaTargetPolicy targetPolicy;

    /**
     * 在指定决策bar起点评估β决策并落库。
     * <p>
     * 以(portfolioCode=VIP_BETA, decision_bar_start_time)为幂等键: 已存在决策直接返回,
     * 不重复计算、不重复落库。
     *
     * @param decisionBarStart 决策bar起点(小时收盘信号bar,分钟为45)
     * @param cutoverMode      是否切流模式(切流模式当前持仓视为空仓)
     * @return 已存在或新落库的β决策
     */
    public TornStockBetaDecisionDO evaluateAtCheckpoint(LocalDateTime decisionBarStart, boolean cutoverMode) {
        Objects.requireNonNull(decisionBarStart, "β决策bar开始时间不能为空");
        TornStockBetaDecisionDO existing = betaDecisionDao.selectByPortfolioAndDecisionBar(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE, decisionBarStart);
        if (existing != null) {
            log.info("β决策已存在,幂等短路: decisionId={}, decisionBarStart={}, decisionType={}, status={}",
                    existing.getId(), decisionBarStart, existing.getDecisionType(), existing.getExecutionStatus());
            return existing;
        }
        StockBetaHourlyMatrix matrix = closeService.loadCausalMatrix(decisionBarStart);
        List<StockBetaRankingItem> rankings = scoreCalculator.calculateLatestRankings(matrix);
        TornStockVirtualBatchDO currentBatch = cutoverMode ? null : findOpenBetaBatch();
        Integer currentStocksId = currentBatch == null ? null : currentBatch.getStocksId();
        StockBetaTargetPolicy.TargetDecision target = targetPolicy.evaluate(rankings, currentStocksId, cutoverMode);
        TornStockBetaDecisionDO decision = buildDecision(decisionBarStart, target, currentBatch, rankings);
        if (!betaDecisionDao.save(decision)) {
            throw new IllegalStateException("β决策落库失败: decisionBarStart=" + decisionBarStart);
        }
        log.info("β决策落库: decisionId={}, decisionBarStart={}, executionBarStart={}, decisionType={}, status={}, "
                        + "currentStocksId={}, selectedStocksId={}, scoreGap={}, validStocks={}",
                decision.getId(), decisionBarStart, decision.getExecutionBarStartTime(), decision.getDecisionType(),
                decision.getExecutionStatus(), decision.getCurrentStocksId(), decision.getSelectedStocksId(),
                decision.getScoreGap(), decision.getValidStockCount());
        return decision;
    }

    /**
     * 查询当前VIP_BETA唯一OPEN持仓批次。
     *
     * @return OPEN持仓批次;空仓返回null
     * @throws IllegalStateException 存在多于一条OPEN批次时抛出
     */
    private TornStockVirtualBatchDO findOpenBetaBatch() {
        List<TornStockVirtualBatchDO> activeBatches = virtualBatchDao.selectActiveAlphaBatches(
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        List<TornStockVirtualBatchDO> openBatches = activeBatches == null ? List.of() : activeBatches.stream()
                .filter(batch -> StockBatchStatusEnum.OPEN.getCode().equals(batch.getBatchStatus()))
                .toList();
        if (openBatches.size() > 1) {
            throw new IllegalStateException("VIP_BETA当前OPEN持仓数量异常: open=" + openBatches.size());
        }
        return openBatches.isEmpty() ? null : openBatches.getFirst();
    }

    /**
     * 组装β决策持久化对象。
     *
     * @param decisionBarStart 决策bar起点
     * @param target           目标判别结果
     * @param currentBatch     当前持仓批次(空仓为null)
     * @param rankings         排名列表
     * @return 待落库决策
     */
    private TornStockBetaDecisionDO buildDecision(LocalDateTime decisionBarStart,
                                                  StockBetaTargetPolicy.TargetDecision target,
                                                  TornStockVirtualBatchDO currentBatch,
                                                  List<StockBetaRankingItem> rankings) {
        StockBetaDecisionTypeEnum decisionType = target.decisionType();
        StockBetaRankingItem selected = target.selected();
        StockBetaRankingItem current = target.current();
        TornStockBetaDecisionDO decision = new TornStockBetaDecisionDO();
        decision.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        decision.setRuleVersion(StockBetaRuleDefinition.RULE_VERSION);
        decision.setStockUniverseVersion(StockBetaRuleDefinition.STOCK_UNIVERSE_VERSION);
        decision.setDecisionBarStartTime(decisionBarStart);
        decision.setExecutionBarStartTime(StockBetaRuleDefinition.executionBarStart(decisionBarStart));
        decision.setDecisionType(decisionType.name());
        decision.setCurrentBatchId(currentBatch == null ? null : currentBatch.getId());
        decision.setCurrentStocksId(resolveCurrentStocksId(currentBatch, current));
        decision.setCurrentOuScore(toScore(current));
        decision.setSelectedStocksId(selected == null ? null : selected.stocksId());
        decision.setSelectedOuScore(toScore(selected));
        decision.setScoreGap(target.scoreGap());
        decision.setThresholdDelta(StockBetaRuleDefinition.SWITCH_THRESHOLD_DELTA);
        decision.setValidStockCount(rankings.size());
        decision.setSignalReferencePrice(selected == null ? null : selected.signalPrice());
        decision.setRankingSnapshotJson(buildRankingSnapshot(decisionBarStart, rankings, current, currentBatch));
        decision.setExecutionStatus(resolveExecutionStatus(decisionType));
        decision.setFailureReason(resolveFailureReason(decisionType, rankings.size(), currentBatch,
                current != null || currentBatch == null));
        decision.setRebalanceBatchId(null);
        return decision;
    }

    /**
     * 解析决策记录中的当前持仓股票ID(即使该持仓不在有效排名中也如实记录)。
     *
     * @param currentBatch 当前持仓批次
     * @param current      当前持仓排名项
     * @return 当前持仓股票ID;空仓为null
     */
    private Integer resolveCurrentStocksId(TornStockVirtualBatchDO currentBatch, StockBetaRankingItem current) {
        if (current != null) {
            return current.stocksId();
        }
        return currentBatch == null ? null : currentBatch.getStocksId();
    }

    /**
     * 排名项评分转金额精度BigDecimal。
     *
     * @param item 排名项
     * @return 评分;排名项为null时返回null
     */
    private BigDecimal toScore(StockBetaRankingItem item) {
        return item == null ? null : BigDecimal.valueOf(item.ouScore());
    }

    /**
     * 解析决策对应的执行状态。
     *
     * @param decisionType 决策类型
     * @return PENDING/SKIPPED_HOLD/FAILED_DATA
     */
    private String resolveExecutionStatus(StockBetaDecisionTypeEnum decisionType) {
        if (decisionType == StockBetaDecisionTypeEnum.BETA_HOLD) {
            return STATUS_SKIPPED_HOLD;
        }
        if (decisionType == StockBetaDecisionTypeEnum.DATA_INSUFFICIENT) {
            return STATUS_FAILED_DATA;
        }
        return STATUS_PENDING;
    }

    /**
     * 构建数据不足时的失败原因摘要。
     *
     * @param decisionType    决策类型
     * @param validStockCount 有效股票数量
     * @param currentBatch    当前持仓批次
     * @param currentRanked   当前持仓是否具有有效排名(空仓视为true)
     * @return 失败原因;非DATA_INSUFFICIENT返回null
     */
    private String resolveFailureReason(StockBetaDecisionTypeEnum decisionType, int validStockCount,
                                        TornStockVirtualBatchDO currentBatch, boolean currentRanked) {
        if (decisionType != StockBetaDecisionTypeEnum.DATA_INSUFFICIENT) {
            return null;
        }
        if (validStockCount < StockBetaRuleDefinition.MIN_VALID_STOCKS) {
            return "有效股票数不足: " + validStockCount + " < " + StockBetaRuleDefinition.MIN_VALID_STOCKS;
        }
        if (!currentRanked && currentBatch != null) {
            return "当前持仓缺少有效评分: stocksId=" + currentBatch.getStocksId();
        }
        return "β决策数据不足";
    }

    /**
     * 构建排名快照JSON(Top5 + 当前持仓)。
     *
     * @param decisionBarStart 决策bar起点
     * @param rankings         排名列表
     * @param current          当前持仓排名项
     * @param currentBatch     当前持仓批次
     * @return JSON文本
     */
    private String buildRankingSnapshot(LocalDateTime decisionBarStart, List<StockBetaRankingItem> rankings,
                                        StockBetaRankingItem current, TornStockVirtualBatchDO currentBatch) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("portfolioCode", StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        snapshot.put("decisionBarStartTime", decisionBarStart.toString());
        snapshot.put("validStockCount", rankings.size());
        snapshot.put("topFive", rankings.stream().limit(SNAPSHOT_TOP_N).map(this::toSnapshotItem).toList());
        snapshot.put("currentHolding", buildCurrentHoldingSnapshot(current, currentBatch));
        return JsonUtils.objToJson(snapshot);
    }

    /**
     * 构建当前持仓快照。
     *
     * @param current      当前持仓排名项
     * @param currentBatch 当前持仓批次
     * @return 快照Map;空仓返回null
     */
    private Map<String, Object> buildCurrentHoldingSnapshot(StockBetaRankingItem current,
                                                             TornStockVirtualBatchDO currentBatch) {
        if (currentBatch == null) {
            return null;
        }
        Map<String, Object> holding = current == null ? new LinkedHashMap<>() : toSnapshotItem(current);
        holding.put("batchId", currentBatch.getId());
        holding.put("stocksId", currentBatch.getStocksId());
        return holding;
    }

    /**
     * 将排名项转换为快照Map。
     *
     * @param item 排名项
     * @return 快照Map
     */
    private Map<String, Object> toSnapshotItem(StockBetaRankingItem item) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("stocksId", item.stocksId());
        map.put("rankPosition", item.rankPosition());
        map.put("ouScore", item.ouScore());
        map.put("negRet360Z", item.negRet360Z());
        map.put("expRebound720Z", item.expRebound720Z());
        map.put("negMacd120Z", item.negMacd120Z());
        map.put("signalPrice", item.signalPrice());
        return map;
    }
}
