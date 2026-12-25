package pn.torn.goldeneye.torn.service.stocks.alert.beta.market;

import java.time.LocalDateTime;
import java.util.List;

/**
 * β策略小时收盘价矩阵(轻量不可变值对象)。
 * <p>
 * {@code closes[timeIdx][stockIdx]} 按 {@code [时间][股票]} 二维排列,缺失小时保持
 * {@link Double#NaN},严禁插值或前向填充。
 *
 * @param stocksIds     股票ID列表(矩阵列顺序)
 * @param barStartTimes 小时网格桶起点列表(升序、严格1小时间隔)
 * @param closes        收盘价矩阵,维度为 {@code [timeIdx][stockIdx]},缺失为NaN
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
public record StockBetaHourlyMatrix(
        List<Integer> stocksIds,
        List<LocalDateTime> barStartTimes,
        double[][] closes) {
}
