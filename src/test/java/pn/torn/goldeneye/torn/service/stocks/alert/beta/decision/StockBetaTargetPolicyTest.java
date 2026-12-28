package pn.torn.goldeneye.torn.service.stocks.alert.beta.decision;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking.StockBetaRankingItem;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * β策略目标判别纯策略测试,覆盖有效股票数门槛、空仓建仓类型、1.4评分差严格边界与持仓缺失Fail-Closed。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("β策略目标判别测试")
class StockBetaTargetPolicyTest {
    private final StockBetaTargetPolicy policy = new StockBetaTargetPolicy();

    @Test
    @DisplayName("有效股票数不足30_数据不足不选股")
    void evaluate_insufficientStocks_returnsDataInsufficient() {
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings(29, 12.0, 1), null, false);

        assertEquals(StockBetaDecisionTypeEnum.DATA_INSUFFICIENT, decision.decisionType());
        assertNull(decision.selected());
        assertNull(decision.current());
        assertNull(decision.scoreGap());
    }

    @Test
    @DisplayName("空仓_常规模式选Top1为初始建仓")
    void evaluate_emptyPosition_returnsInitialEntry() {
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings(30, 12.0, 1), null, false);

        assertEquals(StockBetaDecisionTypeEnum.BETA_INITIAL_ENTRY, decision.decisionType());
        assertEquals(1, decision.selected().stocksId());
        assertNull(decision.current());
        assertEquals(0, new BigDecimal("12.0").compareTo(decision.scoreGap()));
    }

    @Test
    @DisplayName("空仓_切流模式选Top1为切流首单")
    void evaluate_cutover_returnsCutoverEntry() {
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings(30, 12.0, 1), null, true);

        assertEquals(StockBetaDecisionTypeEnum.BETA_CUTOVER_ENTRY, decision.decisionType());
        assertEquals(1, decision.selected().stocksId());
    }

    @Test
    @DisplayName("当前持仓为Top1_继续持有")
    void evaluate_currentIsTop1_returnsHold() {
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings(30, 12.0, 1), 1, false);

        assertEquals(StockBetaDecisionTypeEnum.BETA_HOLD, decision.decisionType());
        assertEquals(1, decision.current().stocksId());
        assertEquals(0, BigDecimal.ZERO.compareTo(decision.scoreGap()));
    }

    @Test
    @DisplayName("评分差恰为1.4_不换仓静默持有")
    void evaluate_gapExactlyThreshold_returnsHold() {
        List<StockBetaRankingItem> rankings = boundaryRankings(new BigDecimal("11.4000"));
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings, 5, false);

        assertEquals(StockBetaDecisionTypeEnum.BETA_HOLD, decision.decisionType());
        assertEquals(0, new BigDecimal("1.4000").compareTo(decision.scoreGap()));
        assertEquals(1, decision.selected().stocksId());
        assertEquals(5, decision.current().stocksId());
    }

    @Test
    @DisplayName("评分差严格大于1.4_换仓至Top1")
    void evaluate_gapAboveThreshold_returnsSwitch() {
        List<StockBetaRankingItem> rankings = boundaryRankings(new BigDecimal("11.4001"));
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings, 5, false);

        assertEquals(StockBetaDecisionTypeEnum.BETA_SWITCH, decision.decisionType());
        assertEquals(1, decision.selected().stocksId());
        assertEquals(5, decision.current().stocksId());
        assertEquals(0, new BigDecimal("1.4001").compareTo(decision.scoreGap()));
    }

    @Test
    @DisplayName("当前持仓不在有效排名_数据不足且不盲卖")
    void evaluate_currentMissingFromRankings_returnsDataInsufficient() {
        StockBetaTargetPolicy.TargetDecision decision = policy.evaluate(rankings(30, 12.0, 1), 99, false);

        assertEquals(StockBetaDecisionTypeEnum.DATA_INSUFFICIENT, decision.decisionType());
        assertNull(decision.selected());
        assertNull(decision.current());
        assertNull(decision.scoreGap());
    }

    /**
     * 构建Top1评分明确、含指定持仓评分的排名。
     *
     * @param topScore Top1评分
     * @return 排名列表(30支,股票ID 1为Top1,股票ID 5评分10.0)
     */
    private List<StockBetaRankingItem> boundaryRankings(BigDecimal topScore) {
        List<StockBetaRankingItem> rankings = new ArrayList<>();
        rankings.add(item(1, topScore.doubleValue(), 1));
        rankings.add(item(5, 10.0, 2));
        int rank = 3;
        for (int stocksId = 2; stocksId <= 30; stocksId++) {
            if (stocksId == 5) {
                continue;
            }
            rankings.add(item(stocksId, 9.0, rank++));
        }
        return rankings;
    }

    /**
     * 构建近似均匀递减评分排名。
     *
     * @param count    股票数
     * @param topScore Top1评分
     * @param step     每名次递减百分比
     * @return 排名列表
     */
    private List<StockBetaRankingItem> rankings(int count, double topScore, double step) {
        List<StockBetaRankingItem> rankings = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rankings.add(item(i + 1, topScore - i * step, i + 1));
        }
        return rankings;
    }

    /**
     * 构建单个排名项。
     *
     * @param stocksId 股票ID
     * @param score    OU评分
     * @param rank     名次
     * @return 排名项
     */
    private StockBetaRankingItem item(int stocksId, double score, int rank) {
        return new StockBetaRankingItem(stocksId, score, 0.0, 0.0, 0.0,
                new BigDecimal("100.00"), rank);
    }
}
