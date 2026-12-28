package pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.market.StockBetaHourlyMatrix;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * β策略OU综合评分计算器测试。
 * <p>
 * 合成面板与Python参考实现(ret_full_continuity / vol / zscore / ewm_reset_multi / cs_z / ou_comp)
 * 使用同一确定性价格公式与缺失模式,期望值由参考脚本口径预先计算,验证数值对齐、
 * 缺失不插值、EWMA缺口容错与横截面截断。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("β策略OU综合评分计算器测试")
class StockBetaOuScoreCalculatorTest {
    /**
     * 对齐容差(跨语言libm末位差异远小于该值)。
     */
    private static final double DELTA = 1e-9;

    private final StockBetaOuScoreCalculator calculator = new StockBetaOuScoreCalculator();

    @Test
    @DisplayName("合成面板_与Python参考实现排名与三因子数值对齐")
    void calculateLatestRankings_syntheticPanel_matchesPythonReference() {
        List<StockBetaRankingItem> rankings = calculator.calculateLatestRankings(syntheticMatrix());

        assertEquals(32, rankings.size(), "仅三个标准化因子均有限的股票进入排名");
        assertEquals(List.of(7, 1, 6, 8, 5, 16, 9, 15), rankings.stream().limit(8)
                .map(StockBetaRankingItem::stocksId).toList(), "ouScore降序、stocksId升序");
        for (int i = 0; i < rankings.size(); i++) {
            assertEquals(i + 1, rankings.get(i).rankPosition(), "名次从1连续递增");
        }

        StockBetaRankingItem top1 = rankings.getFirst();
        assertEquals(1.1155487710264553, top1.ouScore(), DELTA);
        assertEquals(1.9666875795622392, top1.negRet360Z(), DELTA);
        assertEquals(-0.5373791744795018, top1.expRebound720Z(), DELTA);
        assertEquals(1.9173379079966288, top1.negMacd120Z(), DELTA);
        assertEquals(536.4625878598239, top1.signalPrice().doubleValue(), DELTA);

        StockBetaRankingItem clipped = rankings.get(1);
        assertEquals(1, clipped.stocksId());
        assertEquals(3.5, clipped.negRet360Z(), 0.0, "横截面Z分数上界截断至3.5");
        assertEquals(-3.5, clipped.expRebound720Z(), 0.0, "横截面Z分数下界截断至-3.5");
        assertEquals(1.0551623108559367, clipped.ouScore(), DELTA);
    }

    @Test
    @DisplayName("历史不足360小时_无有效排名")
    void calculateLatestRankings_shortHistory_returnsEmpty() {
        StockBetaHourlyMatrix matrix = flatMatrix(100, 100.0);
        assertTrue(calculator.calculateLatestRankings(matrix).isEmpty());
    }

    @Test
    @DisplayName("全截面同价无离散度_无有效排名")
    void calculateLatestRankings_zeroDispersion_returnsEmpty() {
        StockBetaHourlyMatrix matrix = flatMatrix(2001, 100.0);
        assertTrue(calculator.calculateLatestRankings(matrix).isEmpty());
    }

    /**
     * 构建与Python参考口径一致的确定性合成面板(2001x35,含零散缺失与整段缺失)。
     *
     * @return 小时矩阵
     */
    private StockBetaHourlyMatrix syntheticMatrix() {
        int timeCount = 2001;
        int stockCount = 35;
        double[][] closes = new double[timeCount][stockCount];
        LocalDateTime start = LocalDateTime.of(2026, 1, 1, 0, 45);
        List<LocalDateTime> times = new ArrayList<>(timeCount);
        for (int t = 0; t < timeCount; t++) {
            times.add(start.plusHours(t));
            for (int s = 0; s < stockCount; s++) {
                closes[t][s] = syntheticClose(t, s);
            }
        }
        return new StockBetaHourlyMatrix(stocks(), times, closes);
    }

    /**
     * 生成合成收盘价,缺失格返回NaN。
     *
     * @param t 时间下标
     * @param s 股票列下标(0..34)
     * @return 收盘价或NaN
     */
    private double syntheticClose(int t, int s) {
        if ((t + 7 * s) % 97 == 0) {
            return Double.NaN;
        }
        if (s == 1 && t >= 1900 && t < 1930) {
            return Double.NaN;
        }
        if (s == 7 && (t == 1500 || t == 1501 || t == 1700)) {
            return Double.NaN;
        }
        double base = 100.0 + s * 4.0 + 0.03 * t * (s + 1);
        double wave = 12.0 * Math.sin((t * 0.013) + s * 0.71) + 4.0 * Math.cos(t * 0.071 + s * 0.33);
        return Math.max(1.0, base + wave);
    }

    /**
     * 构建常量价格面板。
     *
     * @param timeCount  时间格数
     * @param price      恒定价格
     * @return 小时矩阵
     */
    private StockBetaHourlyMatrix flatMatrix(int timeCount, double price) {
        double[][] closes = new double[timeCount][35];
        LocalDateTime start = LocalDateTime.of(2026, 1, 1, 0, 45);
        List<LocalDateTime> times = new ArrayList<>(timeCount);
        for (int t = 0; t < timeCount; t++) {
            times.add(start.plusHours(t));
            for (int s = 0; s < 35; s++) {
                closes[t][s] = price;
            }
        }
        return new StockBetaHourlyMatrix(stocks(), times, closes);
    }

    /**
     * 构建固定35股池。
     *
     * @return 股票ID列表1..35
     */
    private List<Integer> stocks() {
        return IntStream.rangeClosed(1, 35).boxed().toList();
    }
}
