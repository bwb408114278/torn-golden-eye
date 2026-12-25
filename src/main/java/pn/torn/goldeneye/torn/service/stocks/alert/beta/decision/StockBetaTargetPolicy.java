package pn.torn.goldeneye.torn.service.stocks.alert.beta.decision;

import org.springframework.stereotype.Component;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking.StockBetaRankingItem;

import java.math.BigDecimal;
import java.util.List;

/**
 * β策略目标判别纯策略(零DAO、零时钟)。
 * <p>
 * 规则:
 * <ul>
 *   <li>有效股票数 &lt; 30 -&gt; DATA_INSUFFICIENT;</li>
 *   <li>无当前持仓 -&gt; 选Top1(BETA_INITIAL_ENTRY或BETA_CUTOVER_ENTRY);</li>
 *   <li>有当前持仓但排名中找不到有效得分 -&gt; DATA_INSUFFICIENT(Fail-Closed,不盲卖);</li>
 *   <li>Top1即当前持仓,或评分差 &lt;= 1.4000 -&gt; BETA_HOLD(静默);</li>
 *   <li>仅当评分差严格大于1.4000 -&gt; BETA_SWITCH。</li>
 * </ul>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Component
public class StockBetaTargetPolicy {
    /**
     * 依据排名与当前持仓判别目标决策。
     *
     * @param rankings        有效股票排名(已按ouScore降序、stocksId升序)
     * @param currentStocksId 当前持仓股票ID;空仓为null
     * @param cutoverMode     是否切流模式(空仓首单决策类型为BETA_CUTOVER_ENTRY)
     * @return 目标判别结果
     */
    public TargetDecision evaluate(List<StockBetaRankingItem> rankings, Integer currentStocksId, boolean cutoverMode) {
        List<StockBetaRankingItem> validRankings = rankings == null ? List.of() : rankings;
        if (validRankings.size() < StockBetaRuleDefinition.MIN_VALID_STOCKS) {
            return new TargetDecision(StockBetaDecisionTypeEnum.DATA_INSUFFICIENT, null, null, null);
        }
        StockBetaRankingItem top1 = validRankings.getFirst();
        if (currentStocksId == null) {
            return new TargetDecision(resolveEntryType(cutoverMode), top1, null,
                    BigDecimal.valueOf(top1.ouScore()));
        }
        StockBetaRankingItem current = findRanking(validRankings, currentStocksId);
        if (current == null) {
            return new TargetDecision(StockBetaDecisionTypeEnum.DATA_INSUFFICIENT, null, null, null);
        }
        BigDecimal scoreGap = BigDecimal.valueOf(top1.ouScore()).subtract(BigDecimal.valueOf(current.ouScore()));
        if (top1.stocksId().equals(currentStocksId)
                || scoreGap.compareTo(StockBetaRuleDefinition.SWITCH_THRESHOLD_DELTA) <= 0) {
            return new TargetDecision(StockBetaDecisionTypeEnum.BETA_HOLD, top1, current, scoreGap);
        }
        return new TargetDecision(StockBetaDecisionTypeEnum.BETA_SWITCH, top1, current, scoreGap);
    }

    /**
     * 解析空仓建仓决策类型。
     *
     * @param cutoverMode 是否切流模式
     * @return 切流模式返回BETA_CUTOVER_ENTRY,否则返回BETA_INITIAL_ENTRY
     */
    private StockBetaDecisionTypeEnum resolveEntryType(boolean cutoverMode) {
        if (cutoverMode) {
            return StockBetaDecisionTypeEnum.BETA_CUTOVER_ENTRY;
        }
        return StockBetaDecisionTypeEnum.BETA_INITIAL_ENTRY;
    }

    /**
     * 在排名中查找指定股票。
     *
     * @param rankings  排名
     * @param stocksId  股票ID
     * @return 命中排名项;不存在返回null
     */
    private StockBetaRankingItem findRanking(List<StockBetaRankingItem> rankings, Integer stocksId) {
        for (StockBetaRankingItem item : rankings) {
            if (stocksId.equals(item.stocksId())) {
                return item;
            }
        }
        return null;
    }

    /**
     * β目标判别结果。
     *
     * @param decisionType 决策类型
     * @param selected     决策选中的目标排名项(无目标为null)
     * @param current      当前持仓的排名项(无当前持仓或持仓无有效得分为null)
     * @param scoreGap     选中目标与当前持仓(空仓时基准为0)的OU评分差
     */
    public record TargetDecision(
            StockBetaDecisionTypeEnum decisionType,
            StockBetaRankingItem selected,
            StockBetaRankingItem current,
            BigDecimal scoreGap) {
    }
}
