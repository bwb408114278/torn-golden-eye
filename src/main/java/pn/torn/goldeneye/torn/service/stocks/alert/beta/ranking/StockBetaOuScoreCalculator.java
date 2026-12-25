package pn.torn.goldeneye.torn.service.stocks.alert.beta.ranking;

import org.springframework.stereotype.Component;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.market.StockBetaHourlyMatrix;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * β策略OU综合评分纯计算器(零DAO、零时钟)。
 * <p>
 * 数值算法与策略验证脚本的 {@code ret_full_continuity / vol / zscore / ewm_reset_multi / cs_z}
 * 精确对齐,只使用矩阵最后一行(决策bar时点)的观测:
 * <ol>
 *   <li>因子1: {@code ln(P[t]/P[t-360])}(两端点有限正数),取负后横截面Z分数;</li>
 *   <li>因子2: 最近120个连续小时对数收益的总体标准差(ddof=0,有效数≥ceil(0.85*120)),
 *       与最近720格含t的收盘价总体Z分数(有效数≥ceil(0.85*720),std&gt;1e-15),
 *       {@code exp720=-zscore720*vol120} 后横截面Z分数;</li>
 *   <li>因子3: EWMA(120)与EWMA(480)作用于ln(P)(adjust=false),缺失格输出NaN且既不更新也不重置
 *       状态与有效计数,有效计数≥span才输出;{@code macd=ewm120-ewm480},取负后横截面Z分数;</li>
 *   <li>横截面Z分数: 有效值上总体均值/总体标准差,至少2个有效值且std&gt;1e-15,截断至[-3.5,3.5];</li>
 *   <li>仅三个标准化因子均有限才有效,{@code ouScore=(f1+f2+f3)/3.0},排序ouScore降序、stocksId升序。</li>
 * </ol>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Component
public class StockBetaOuScoreCalculator {
    /**
     * 标准差有效阈值(对齐Python cs_z/zscore的sd &gt; 1e-15)。
     */
    private static final double MIN_STD = 1e-15;
    /**
     * 横截面Z分数最少有效股票数。
     */
    private static final int CS_Z_MIN_VALID = 2;

    /**
     * 计算给定小时矩阵最后一个时点的最新排名。
     *
     * @param matrix 小时收盘价矩阵,最后一行为决策bar时点
     * @return 按ouScore降序、stocksId升序排列的有效股票排名;矩阵为空或无有效股票时返回空列表
     */
    public List<StockBetaRankingItem> calculateLatestRankings(StockBetaHourlyMatrix matrix) {
        if (matrix == null || matrix.closes() == null || matrix.stocksIds() == null
                || matrix.stocksIds().isEmpty() || matrix.closes().length == 0) {
            return List.of();
        }
        double[][] closes = matrix.closes();
        int latest = closes.length - 1;
        double[][] logCloses = buildLogCloses(closes);
        double[][] hourlyLogReturns = buildHourlyLogReturns(logCloses, closes);
        double[] negRet360Z = crossSectionalZ(negate(retFullContinuityLatest(closes,
                StockBetaRuleDefinition.RET_LOOKBACK_HOURS)));
        double[] expRebound720Z = crossSectionalZ(buildExpReboundRaw(closes, hourlyLogReturns));
        double[] negMacd120Z = crossSectionalZ(buildNegMacdRaw(logCloses));
        List<RankedCandidate> candidates = collectCandidates(matrix.stocksIds(), closes, latest,
                negRet360Z, expRebound720Z, negMacd120Z);
        candidates.sort(candidateComparator());
        return toRankingItems(candidates);
    }

    /**
     * 构建有效收盘价的对数矩阵,缺失或非正价格保持NaN。
     *
     * @param closes 收盘价矩阵
     * @return 对数收盘价矩阵
     */
    private double[][] buildLogCloses(double[][] closes) {
        double[][] logCloses = new double[closes.length][closes[0].length];
        for (int t = 0; t < closes.length; t++) {
            for (int s = 0; s < closes[t].length; s++) {
                double close = closes[t][s];
                if (isValidPrice(close)) {
                    logCloses[t][s] = Math.log(close);
                } else {
                    logCloses[t][s] = Double.NaN;
                }
            }
        }
        return logCloses;
    }

    /**
     * 构建相邻小时对数收益: 仅相邻两格均有效时存在值,否则NaN。
     *
     * @param logCloses 对数收盘价矩阵
     * @param closes    收盘价矩阵
     * @return 小时对数收益矩阵
     */
    private double[][] buildHourlyLogReturns(double[][] logCloses, double[][] closes) {
        double[][] returns = new double[logCloses.length][closes[0].length];
        for (int t = 0; t < logCloses.length; t++) {
            for (int s = 0; s < closes[t].length; s++) {
                if (t >= 1 && isValidPrice(closes[t][s]) && isValidPrice(closes[t - 1][s])) {
                    returns[t][s] = logCloses[t][s] - logCloses[t - 1][s];
                } else {
                    returns[t][s] = Double.NaN;
                }
            }
        }
        return returns;
    }

    /**
     * 计算最后时点的完整连续对数收益 {@code ln(P[t]/P[t-L])}: 仅精确观测端点,不插值不前填。
     *
     * @param closes   收盘价矩阵
     * @param lookback 回看小时数
     * @return 各股票最后时点的对数收益;端点缺失或窗口不足为NaN
     */
    private double[] retFullContinuityLatest(double[][] closes, int lookback) {
        int timeCount = closes.length;
        double[] out = nanArray(closes[0].length);
        if (lookback >= timeCount) {
            return out;
        }
        for (int s = 0; s < out.length; s++) {
            double endPrice = closes[timeCount - 1][s];
            double startPrice = closes[timeCount - 1 - lookback][s];
            if (!isValidPrice(endPrice) || !isValidPrice(startPrice)) {
                continue;
            }
            double value = Math.log(endPrice / startPrice);
            if (Double.isFinite(value)) {
                out[s] = value;
            }
        }
        return out;
    }

    /**
     * 计算最后时点的因果EWMA(adjust=false, 缺失不更新不重置, 计数≥span才输出)。
     *
     * @param logCloses 对数收盘价矩阵
     * @param span      EWMA跨度
     * @return 各股票最后时点的EWMA值;不满足条件为NaN
     */
    private double[] causalEwmLatest(double[][] logCloses, int span) {
        int timeCount = logCloses.length;
        int stockCount = logCloses[0].length;
        double[] out = nanArray(stockCount);
        double alpha = 2.0 / (span + 1.0);
        double beta = 1.0 - alpha;
        for (int s = 0; s < stockCount; s++) {
            double prev = 0.0;
            int count = 0;
            for (int t = 0; t < timeCount; t++) {
                double x = logCloses[t][s];
                if (!Double.isFinite(x)) {
                    continue;
                }
                prev = count > 0 ? beta * prev + alpha * x : x;
                count++;
            }
            if (Double.isFinite(logCloses[timeCount - 1][s]) && count >= span) {
                out[s] = prev;
            }
        }
        return out;
    }

    /**
     * 构建最后时点的负MACD原始值 {@code -(ewm120 - ewm480)}。
     *
     * @param logCloses 对数收盘价矩阵
     * @return 负MACD原始值数组
     */
    private double[] buildNegMacdRaw(double[][] logCloses) {
        double[] fast = causalEwmLatest(logCloses, StockBetaRuleDefinition.EWMA_FAST_SPAN);
        double[] slow = causalEwmLatest(logCloses, StockBetaRuleDefinition.EWMA_SLOW_SPAN);
        double[] negMacd = nanArray(fast.length);
        for (int s = 0; s < fast.length; s++) {
            if (Double.isFinite(fast[s]) && Double.isFinite(slow[s])) {
                negMacd[s] = -(fast[s] - slow[s]);
            }
        }
        return negMacd;
    }

    /**
     * 构建最后时点的预期反弹原始值 {@code exp720 = -zscore720 * vol120}。
     *
     * @param closes           收盘价矩阵
     * @param hourlyLogReturns 小时对数收益矩阵
     * @return exp720原始值数组
     */
    private double[] buildExpReboundRaw(double[][] closes, double[][] hourlyLogReturns) {
        double[] vol120 = rollingHourlyVolatility(hourlyLogReturns,
                StockBetaRuleDefinition.VOL_LOOKBACK_HOURS);
        double[] zscore720 = rollingCloseZScore(closes, StockBetaRuleDefinition.ZSCORE_LOOKBACK_HOURS);
        double[] out = nanArray(zscore720.length);
        for (int s = 0; s < out.length; s++) {
            if (Double.isFinite(zscore720[s]) && Double.isFinite(vol120[s])) {
                out[s] = -zscore720[s] * vol120[s];
            }
        }
        return out;
    }

    /**
     * 计算最后时点最近window格小时对数收益的总体标准差(ddof=0)。
     *
     * @param hourlyLogReturns 小时对数收益矩阵
     * @param window           窗口长度
     * @return 各股票波动率;有效数不足或窗口不足为NaN
     */
    private double[] rollingHourlyVolatility(double[][] hourlyLogReturns, int window) {
        int timeCount = hourlyLogReturns.length;
        int stockCount = hourlyLogReturns[0].length;
        double[] out = nanArray(stockCount);
        if (window > timeCount) {
            return out;
        }
        int start = timeCount - window;
        int minCount = minValidCount(window);
        for (int s = 0; s < stockCount; s++) {
            int count = 0;
            double sum = 0.0;
            for (int t = start; t < timeCount; t++) {
                double value = hourlyLogReturns[t][s];
                if (Double.isFinite(value)) {
                    sum += value;
                    count++;
                }
            }
            if (count < minCount) {
                continue;
            }
            double mean = sum / count;
            double squaredDeviation = 0.0;
            for (int t = start; t < timeCount; t++) {
                double value = hourlyLogReturns[t][s];
                if (Double.isFinite(value)) {
                    double deviation = value - mean;
                    squaredDeviation += deviation * deviation;
                }
            }
            out[s] = Math.sqrt(Math.max(squaredDeviation / count, 0.0));
        }
        return out;
    }

    /**
     * 计算最后时点最近window格收盘价的总体Z分数(ddof=0)。
     *
     * @param closes 收盘价矩阵
     * @param window 窗口长度(含最后时点)
     * @return 各股票收盘价Z分数;有效数不足、std过小或最后时点价格无效为NaN
     */
    private double[] rollingCloseZScore(double[][] closes, int window) {
        int timeCount = closes.length;
        int stockCount = closes[0].length;
        double[] out = nanArray(stockCount);
        if (window > timeCount) {
            return out;
        }
        int start = timeCount - window;
        int minCount = minValidCount(window);
        for (int s = 0; s < stockCount; s++) {
            double latestPrice = closes[timeCount - 1][s];
            if (!isValidPrice(latestPrice)) {
                continue;
            }
            out[s] = closeZScore(closes, start, timeCount, s, latestPrice, minCount);
        }
        return out;
    }

    /**
     * 计算单只股票在给定窗口内的收盘价总体Z分数(ddof=0)。
     *
     * @param closes      收盘价矩阵
     * @param start       窗口起始下标(含)
     * @param end         窗口结束下标(不含,等于时间格总数)
     * @param stockIndex  股票列下标
     * @param latestPrice 窗口最后时点的有效收盘价
     * @param minCount    窗口最低有效观测数
     * @return 收盘价Z分数;有效数不足、std过小或窗口不足时为NaN
     */
    private double closeZScore(double[][] closes, int start, int end, int stockIndex,
                               double latestPrice, int minCount) {
        int count = 0;
        double sum = 0.0;
        for (int t = start; t < end; t++) {
            double price = closes[t][stockIndex];
            if (isValidPrice(price)) {
                sum += price;
                count++;
            }
        }
        if (count < minCount) {
            return Double.NaN;
        }
        double mean = sum / count;
        double squaredDeviation = 0.0;
        for (int t = start; t < end; t++) {
            double price = closes[t][stockIndex];
            if (isValidPrice(price)) {
                double deviation = price - mean;
                squaredDeviation += deviation * deviation;
            }
        }
        double std = Math.sqrt(Math.max(squaredDeviation / count, 0.0));
        if (std > MIN_STD) {
            return (latestPrice - mean) / std;
        }
        return Double.NaN;
    }

    /**
     * 对一行原始因子做横截面Z分数: 总体均值/总体标准差,至少2个有效值且std&gt;1e-15,截断至[-3.5,3.5]。
     *
     * @param raw 原始因子行
     * @return 横截面Z分数;无效输入位置为NaN,整行不满足条件时全为NaN
     */
    private double[] crossSectionalZ(double[] raw) {
        double[] out = nanArray(raw.length);
        int count = 0;
        double sum = 0.0;
        for (double value : raw) {
            if (Double.isFinite(value)) {
                sum += value;
                count++;
            }
        }
        if (count < CS_Z_MIN_VALID) {
            return out;
        }
        double mean = sum / count;
        double squaredDeviation = 0.0;
        for (double value : raw) {
            if (Double.isFinite(value)) {
                double deviation = value - mean;
                squaredDeviation += deviation * deviation;
            }
        }
        double std = Math.sqrt(Math.max(squaredDeviation / count, 0.0));
        if (!Double.isFinite(std) || std <= MIN_STD) {
            return out;
        }
        for (int i = 0; i < raw.length; i++) {
            if (Double.isFinite(raw[i])) {
                double z = (raw[i] - mean) / std;
                out[i] = Math.clamp(z, -StockBetaRuleDefinition.CS_Z_CLIP, StockBetaRuleDefinition.CS_Z_CLIP);
            }
        }
        return out;
    }

    /**
     * 收集三个标准化因子均有限的候选股票。
     *
     * @param stocksIds      股票ID列表
     * @param closes         收盘价矩阵
     * @param latest         最后时点下标
     * @param negRet360Z     因子1
     * @param expRebound720Z 因子2
     * @param negMacd120Z    因子3
     * @return 候选列表
     */
    private List<RankedCandidate> collectCandidates(List<Integer> stocksIds, double[][] closes, int latest,
                                                    double[] negRet360Z, double[] expRebound720Z,
                                                    double[] negMacd120Z) {
        List<RankedCandidate> candidates = new ArrayList<>();
        for (int s = 0; s < stocksIds.size(); s++) {
            double f1 = negRet360Z[s];
            double f2 = expRebound720Z[s];
            double f3 = negMacd120Z[s];
            double signalPrice = closes[latest][s];
            if (!Double.isFinite(f1) || !Double.isFinite(f2) || !Double.isFinite(f3)
                    || !isValidPrice(signalPrice)) {
                continue;
            }
            double rawScore = (f1 + f2 + f3) / 3.0;
            if (!Double.isFinite(rawScore)) {
                continue;
            }
            double score = rawScore == 0.0 ? 0.0 : rawScore;
            candidates.add(new RankedCandidate(stocksIds.get(s), score, f1, f2, f3,
                    BigDecimal.valueOf(signalPrice)));
        }
        return candidates;
    }

    /**
     * 构建确定性排名比较器: ouScore降序, stocksId升序。
     *
     * @return 排名比较器
     */
    private Comparator<RankedCandidate> candidateComparator() {
        return (left, right) -> {
            int scoreCompare = Double.compare(right.ouScore, left.ouScore);
            if (scoreCompare != 0) {
                return scoreCompare;
            }
            return Integer.compare(left.stocksId, right.stocksId);
        };
    }

    /**
     * 将排序后的候选转换为对外排名项。
     *
     * @param candidates 已排序候选
     * @return 排名项列表
     */
    private List<StockBetaRankingItem> toRankingItems(List<RankedCandidate> candidates) {
        List<StockBetaRankingItem> items = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            RankedCandidate candidate = candidates.get(i);
            items.add(new StockBetaRankingItem(candidate.stocksId(), candidate.ouScore(),
                    candidate.negRet360Z(), candidate.expRebound720Z(), candidate.negMacd120Z(),
                    candidate.signalPrice(), i + 1));
        }
        return List.copyOf(items);
    }

    /**
     * 计算窗口最低有效观测数: ceil(0.85*window)。
     *
     * @param window 窗口长度
     * @return 最低有效数量
     */
    private int minValidCount(int window) {
        return (int) Math.ceil(StockBetaRuleDefinition.MIN_VALID_RATIO * window);
    }

    /**
     * 判断价格是否为有限正数。
     *
     * @param price 价格
     * @return 有限正数返回true
     */
    private boolean isValidPrice(double price) {
        return Double.isFinite(price) && price > 0;
    }

    /**
     * 对数组取负,NaN保持NaN。
     *
     * @param values 原始数组
     * @return 取负后的新数组
     */
    private double[] negate(double[] values) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = -values[i];
        }
        return out;
    }

    /**
     * 构建全NaN数组。
     *
     * @param length 数组长度
     * @return 全NaN数组
     */
    private double[] nanArray(int length) {
        double[] out = new double[length];
        Arrays.fill(out, Double.NaN);
        return out;
    }

    /**
     * 有效候选(排序前)。
     *
     * @param stocksId       股票ID
     * @param ouScore        OU综合评分
     * @param negRet360Z     因子1
     * @param expRebound720Z 因子2
     * @param negMacd120Z    因子3
     * @param signalPrice    信号参考价
     */
    private record RankedCandidate(
            Integer stocksId,
            double ouScore,
            double negRet360Z,
            double expRebound720Z,
            double negMacd120Z,
            BigDecimal signalPrice) {
    }
}
