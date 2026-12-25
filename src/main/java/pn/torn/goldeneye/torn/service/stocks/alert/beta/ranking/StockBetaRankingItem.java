package pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking;

import java.math.BigDecimal;

/**
 * β策略OU综合评分排名项。
 * <p>
 * 仅包含三个标准化因子全部有限的有效股票,按 {@code ouScore DESC -> stocksId ASC} 确定排名。
 *
 * @param stocksId        股票ID
 * @param ouScore         OU综合评分=(negRet360Z+expRebound720Z+negMacd120Z)/3
 * @param negRet360Z      负360小时对数收益的横截面Z分数
 * @param expRebound720Z  预期反弹因子(-zscore720*vol120)的横截面Z分数
 * @param negMacd120Z     负EWMA(120-480)对数价差的横截面Z分数
 * @param signalPrice     决策bar的收盘价
 * @param rankPosition    排名名次(从1开始)
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
public record StockBetaRankingItem(
        Integer stocksId,
        double ouScore,
        double negRet360Z,
        double expRebound720Z,
        double negMacd120Z,
        BigDecimal signalPrice,
        int rankPosition) {
}
