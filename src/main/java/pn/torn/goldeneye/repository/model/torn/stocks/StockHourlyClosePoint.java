package pn.torn.goldeneye.repository.model.torn.stocks;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 股票小时收盘15分钟bar的三列窄投影。
 * <p>
 * 仅承载β策略小时收盘查询所需的股票ID、bar开始时间与最后价格，避免读取整行bar。
 *
 * @param stocksId     股票ID
 * @param barStartTime 小时收盘bar开始时间（分钟为45）
 * @param lastPrice    该15分钟bar的最后实际价格
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
public record StockHourlyClosePoint(
        Integer stocksId,
        LocalDateTime barStartTime,
        BigDecimal lastPrice) {
}
