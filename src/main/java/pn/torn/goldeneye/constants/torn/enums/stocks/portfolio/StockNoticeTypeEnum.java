package pn.torn.goldeneye.constants.torn.enums.stocks.portfolio;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

/**
 * 股票通知类型枚举 - 组合事件通知的分类
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.07.24
 */
@Getter
@RequiredArgsConstructor
public enum StockNoticeTypeEnum {
    /**
     * 买入通知 - 批次买入时触发
     */
    BUY("BUY", "买入通知"),
    /**
     * 卖出通知 - 批次卖出时触发
     */
    SELL("SELL", "卖出通知"),
    /**
     * 阿尔法原子换仓通知 - 原仓卖出与新仓买入
     */
    ALPHA_REBALANCE("ALPHA_REBALANCE", "阿尔法换仓通知"),
    /**
     * 每日摘要 - 每日组合汇总
     */
    DAILY_SUMMARY("DAILY_SUMMARY", "每日摘要"),
    /**
     * 年度报告 - 每年1月1日结算上一自然年后发送
     */
    ANNUAL_SETTLEMENT("ANNUAL_SETTLEMENT", "年度结算年报"),
    /**
     * 阿尔法继续持有通知 - 决策日目标未变化时发出,独立发送且不并入日报
     */
    ALPHA_HOLD("ALPHA_HOLD", "阿尔法继续持有通知"),
    /**
     * β建仓提醒 - β策略新建立仓位时触发
     */
    BETA_ENTRY("BETA_ENTRY", "β建仓提醒"),
    /**
     * β换仓提醒 - β策略执行换仓时触发
     */
    BETA_REBALANCE("BETA_REBALANCE", "β换仓提醒"),
    /**
     * α退役切换β公告 - α切换至β时发送的自包含公告
     */
    BETA_CUTOVER("BETA_CUTOVER", "α退役切换β公告"),
    ;

    /**
     * 英文编码
     */
    private final String code;
    /**
     * 中文展示
     */
    private final String chineseDisplay;

    /**
     * 根据编码获取枚举值
     *
     * @param code 英文编码
     * @return 对应的枚举值
     * @throws IllegalArgumentException 编码不存在时抛出
     */
    public static StockNoticeTypeEnum fromCode(String code) {
        return Arrays.stream(values())
                .filter(e -> e.code.equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知通知类型编码: " + code));
    }
}
