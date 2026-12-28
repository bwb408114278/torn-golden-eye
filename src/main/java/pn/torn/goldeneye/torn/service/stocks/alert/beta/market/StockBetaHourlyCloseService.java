package pn.torn.goldeneye.torn.service.stocks.alert.beta.market;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockMarketBar15mDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.StockHourlyClosePoint;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.market.Stock15mBarBuildService;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * β策略小时收盘行情加载服务。
 * <p>
 * 从15分钟bar窄投影中读取小时收盘价,严格按1小时网格对齐填入矩阵;
 * 缺失小时保持NaN,不插值、不前向填充,保证全部因子严格因果。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Service
@RequiredArgsConstructor
public class StockBetaHourlyCloseService {
    /**
     * 小时分钟数。
     */
    private static final int MINUTES_PER_HOUR = 60;

    private final TornStockMarketBar15mDAO bar15mDao;

    /**
     * 加载截至决策bar起始时间的因果小时收盘价矩阵。
     * <p>
     * 查询范围 {@code [decisionBarStart - 2000h, decisionBarStart]},按整小时网格填入;
     * 缺失小时保持NaN。
     *
     * @param decisionBarStart 决策bar开始时间(矩阵最后一个小时格)
     * @return 小时收盘价矩阵
     */
    public StockBetaHourlyMatrix loadCausalMatrix(LocalDateTime decisionBarStart) {
        Objects.requireNonNull(decisionBarStart, "决策bar开始时间不能为空");
        List<Integer> stocksIds = StockBetaRuleDefinition.stockUniverse();
        LocalDateTime gridStart = decisionBarStart.minusHours(StockBetaRuleDefinition.HISTORY_LOAD_HOURS);
        int timeCount = StockBetaRuleDefinition.HISTORY_LOAD_HOURS + 1;
        List<LocalDateTime> barStartTimes = buildHourGrid(gridStart, timeCount);
        double[][] closes = buildEmptyCloses(timeCount, stocksIds.size());
        Map<Integer, Integer> stockIndexByStockId = indexStocks(stocksIds);
        List<StockHourlyClosePoint> points = bar15mDao.selectHourlyCloseBars(stocksIds, gridStart,
                decisionBarStart, Stock15mBarBuildService.BUILD_VERSION);
        if (points != null) {
            for (StockHourlyClosePoint point : points) {
                fillPoint(closes, barStartTimes, stockIndexByStockId, gridStart, point);
            }
        }
        return new StockBetaHourlyMatrix(stocksIds, barStartTimes, closes);
    }

    /**
     * 构建连续整小时网格。
     *
     * @param gridStart 网格起点
     * @param timeCount 网格格数
     * @return 升序小时桶起点列表
     */
    private List<LocalDateTime> buildHourGrid(LocalDateTime gridStart, int timeCount) {
        List<LocalDateTime> times = new ArrayList<>(timeCount);
        for (int i = 0; i < timeCount; i++) {
            times.add(gridStart.plusHours(i));
        }
        return List.copyOf(times);
    }

    /**
     * 构建缺失值全为NaN的收盘价矩阵。
     *
     * @param timeCount  时间格数
     * @param stockCount 股票数
     * @return 初始矩阵
     */
    private double[][] buildEmptyCloses(int timeCount, int stockCount) {
        double[][] closes = new double[timeCount][stockCount];
        for (double[] row : closes) {
            Arrays.fill(row, Double.NaN);
        }
        return closes;
    }

    /**
     * 构建股票ID到矩阵列下标的索引。
     *
     * @param stocksIds 股票ID列表
     * @return 股票ID索引
     */
    private Map<Integer, Integer> indexStocks(List<Integer> stocksIds) {
        Map<Integer, Integer> index = new HashMap<>();
        for (int i = 0; i < stocksIds.size(); i++) {
            index.put(stocksIds.get(i), i);
        }
        return index;
    }

    /**
     * 将一个行情点按严格小时网格填入矩阵;非网格点或非法价格直接忽略(保持NaN)。
     *
     * @param closes              收盘价矩阵
     * @param barStartTimes       网格时间列表
     * @param stockIndexByStockId 股票列索引
     * @param gridStart           网格起点
     * @param point               行情点
     */
    private void fillPoint(double[][] closes, List<LocalDateTime> barStartTimes,
                           Map<Integer, Integer> stockIndexByStockId, LocalDateTime gridStart,
                           StockHourlyClosePoint point) {
        if (point == null || point.stocksId() == null || point.barStartTime() == null) {
            return;
        }
        Integer stockIndex = stockIndexByStockId.get(point.stocksId());
        if (stockIndex == null || !isPositiveFinite(point.lastPrice())) {
            return;
        }
        LocalDateTime barStartTime = point.barStartTime();
        int index = timeIndex(barStartTime, gridStart, barStartTimes.size());
        if (index < 0 || !barStartTime.equals(barStartTimes.get(index))) {
            return;
        }
        double price = point.lastPrice().doubleValue();
        if (Double.isFinite(price) && price > 0) {
            closes[index][stockIndex] = price;
        }
    }

    /**
     * 计算给定时间在严格小时网格中的下标;不在网格上返回-1。
     *
     * @param barStartTime 行情bar开始时间
     * @param gridStart    网格起点
     * @param timeCount    网格格数
     * @return 网格下标;非网格点返回-1
     */
    private int timeIndex(LocalDateTime barStartTime, LocalDateTime gridStart, int timeCount) {
        long minutes = Duration.between(gridStart, barStartTime).toMinutes();
        if (minutes < 0 || minutes % MINUTES_PER_HOUR != 0) {
            return -1;
        }
        long index = minutes / MINUTES_PER_HOUR;
        if (index < 0 || index >= timeCount) {
            return -1;
        }
        return (int) index;
    }

    /**
     * 判断价格是否为正的有限数值。
     *
     * @param price 价格
     * @return 有限正数返回true
     */
    private boolean isPositiveFinite(BigDecimal price) {
        if (price == null || price.signum() <= 0) {
            return false;
        }
        double value = price.doubleValue();
        return Double.isFinite(value) && value > 0;
    }
}
