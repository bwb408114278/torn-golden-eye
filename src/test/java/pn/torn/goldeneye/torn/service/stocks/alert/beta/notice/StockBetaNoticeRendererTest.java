package pn.torn.goldeneye.torn.service.stocks.alert.beta.notice;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * β策略通知渲染器测试,逐字校验β建仓、β换仓两腿合一卡片、α退役切流公告(同股/不同股/α无在途仓)
 * 全部模板及单次免责声明、订阅提示约束。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("β策略通知渲染器测试")
class StockBetaNoticeRendererTest {
    private static final LocalDateTime ENTRY_BAR = LocalDateTime.of(2026, 12, 25, 8, 15);
    private static final LocalDateTime REBALANCE_BAR = LocalDateTime.of(2026, 12, 22, 15, 30);
    private static final LocalDateTime CUTOVER_BAR = LocalDateTime.of(2027, 1, 1, 8, 15);

    @Test
    @DisplayName("β建仓_完整模板含标题批次买入参考价跟随有效期免责声明与订阅提示")
    void renderEntry_fullTemplate() {
        TornStockVirtualBatchDO newBatch = betaBatch("BB-2026-12-25-0001", "CNC",
                "12.345", LocalDateTime.of(2026, 12, 31, 8, 0));

        String text = StockBetaNoticeRenderer.renderEntry(newBatch, ENTRY_BAR);

        String expected = "【β建仓】CNC\n" +
                "建仓批次：BB-2026-12-25-0001\n" +
                "买入参考价：$12.35\n" +
                "跟随有效期至：2026-12-31 08:00\n" +
                "执行时间：2026-12-25 08:15\n" +
                "\n" +
                "免责声明：本条为系统虚拟组合的内部记录，不构成投资建议。\n" +
                "私聊发送 g#股票订阅 可开启每次换仓 @ 提醒";
        assertEquals(expected, text);
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.DISCLAIMER));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.SUBSCRIBE_HINT));
    }

    @Test
    @DisplayName("β换仓_两腿合一精简卡片含扣费净变化持有区间与底部单次免责声明")
    void renderRebalance_fullTemplate() {
        TornStockVirtualBatchDO closed = betaBatch("BB-OLD-001", "OLD", "10.00", null);
        closed.setExitReferencePrice(new BigDecimal("11.00"));
        closed.setNetReturn(new BigDecimal("0.10"));
        closed.setEntryTime(LocalDateTime.of(2026, 12, 20, 8, 0));
        closed.setExitTime(LocalDateTime.of(2026, 12, 22, 15, 30));
        TornStockVirtualBatchDO replacement = betaBatch("BB-NEW-002", "NEW", "11.00",
                LocalDateTime.of(2027, 1, 5, 8, 0));

        String text = StockBetaNoticeRenderer.renderRebalance(closed, replacement, REBALANCE_BAR);

        String expected = "【β换仓】OLD → NEW\n" +
                "平仓 OLD（原批次 BB-OLD-001）\n" +
                "买入参考价：$10.00\n" +
                "卖出参考价：$11.00\n" +
                "扣除0.1%卖出费后净变化：+10.00%\n" +
                "持有区间：2天7小时\n" +
                "建仓 NEW（新批次 BB-NEW-002）\n" +
                "买入参考价：$11.00\n" +
                "跟随有效期至：2027-01-05 08:00\n" +
                "执行时间：2026-12-22 15:30\n" +
                "\n" +
                "免责声明：本条为系统虚拟组合的内部记录，不构成投资建议。";
        assertEquals(expected, text);
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.DISCLAIMER), "两腿合一卡片底部只允许单次免责声明");
        assertEquals(0, occurrences(text, "【β建仓】"), "不得混入建仓通知标题");
        assertEquals(0, occurrences(text, StockBetaNoticeRenderer.SUBSCRIBE_HINT));
    }

    @Test
    @DisplayName("β换仓_亏损净变化保留负号且不重复免责声明")
    void renderRebalance_negativeNetReturn_formatsWithMinusSign() {
        TornStockVirtualBatchDO closed = betaBatch("BB-OLD-003", "LOSS", "20.00", null);
        closed.setExitReferencePrice(new BigDecimal("19.20"));
        closed.setNetReturn(new BigDecimal("-0.035"));
        closed.setEntryTime(LocalDateTime.of(2026, 12, 21, 8, 0));
        closed.setExitTime(LocalDateTime.of(2026, 12, 21, 20, 30));
        TornStockVirtualBatchDO replacement = betaBatch("BB-NEW-004", "WIN", "8.80",
                LocalDateTime.of(2027, 1, 5, 8, 0));

        String text = StockBetaNoticeRenderer.renderRebalance(closed, replacement, REBALANCE_BAR);

        assertTrue(text.startsWith("【β换仓】LOSS → WIN\n"));
        assertTrue(text.contains("扣除0.1%卖出费后净变化：-3.50%\n"), "亏损净变化必须保留负号");
        assertTrue(text.contains("持有区间：0天12小时\n"));
        assertTrue(text.contains("跟随有效期至：2027-01-05 08:00"));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.DISCLAIMER));
    }

    @Test
    @DisplayName("α退役切流_同股时逐字输出公告退场段首单建仓与可保留提示")
    void renderCutover_sameStock_fullTemplate() {
        TornStockVirtualBatchDO retiredAlpha = betaBatch("AB-OLD-001", "AAA", "24.00", null);
        retiredAlpha.setExitReferencePrice(new BigDecimal("25.50"));
        retiredAlpha.setNetReturn(new BigDecimal("0.1234"));
        TornStockVirtualBatchDO newBeta = betaBatch("BB-FIRST-001", "AAA", "25.50",
                LocalDateTime.of(2027, 1, 10, 8, 0));

        String text = StockBetaNoticeRenderer.renderCutover(retiredAlpha, newBeta, CUTOVER_BAR, true);

        String expected = "【策略升级｜α正式退役 → β正式启航】\n" +
                "2026 年报已结算完成，即日起由 β 策略正式接棒。\n" +
                "原α仓退场：AAA（原批次 AB-OLD-001）\n" +
                "α退场价格：$25.50\n" +
                "扣除0.1%卖出费后净变化：+12.34%\n" +
                "β首单建仓：AAA（新批次 BB-FIRST-001）\n" +
                "买入参考价：$25.50\n" +
                "跟随有效期至：2027-01-10 08:00\n" +
                "执行时间：2027-01-01 08:15\n" +
                "提示：新老策略标的相同，已持仓成员可直接保留，省去0.1%卖出费\n" +
                "\n" +
                "免责声明：本条为系统虚拟组合的内部记录，不构成投资建议。\n" +
                "私聊发送 g#股票订阅 可开启每次换仓 @ 提醒";
        assertEquals(expected, text);
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.SAME_STOCK_TIP));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.DISCLAIMER));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.SUBSCRIBE_HINT));
    }

    @Test
    @DisplayName("α退役切流_不同股时有原α仓但不输出可保留提示且仍为单次免责声明")
    void renderCutover_differentStock_omitsSameStockTip() {
        TornStockVirtualBatchDO retiredAlpha = betaBatch("AB-OLD-002", "AAA", "24.00", null);
        retiredAlpha.setExitReferencePrice(new BigDecimal("25.50"));
        retiredAlpha.setNetReturn(new BigDecimal("0.0625"));
        TornStockVirtualBatchDO newBeta = betaBatch("BB-FIRST-002", "BBB", "18.80",
                LocalDateTime.of(2027, 1, 10, 8, 0));

        String text = StockBetaNoticeRenderer.renderCutover(retiredAlpha, newBeta, CUTOVER_BAR, false);

        assertTrue(text.startsWith("【策略升级｜α正式退役 → β正式启航】\n"));
        assertTrue(text.contains(StockBetaNoticeRenderer.CUTOVER_DECLARATION));
        assertTrue(text.contains("原α仓退场：AAA（原批次 AB-OLD-002）"));
        assertTrue(text.contains("α退场价格：$25.50"));
        assertTrue(text.contains("扣除0.1%卖出费后净变化：+6.25%"));
        assertTrue(text.contains("β首单建仓：BBB（新批次 BB-FIRST-002）"));
        assertTrue(text.contains("买入参考价：$18.80"));
        assertTrue(text.contains("跟随有效期至：2027-01-10 08:00"));
        assertTrue(text.contains("执行时间：2027-01-01 08:15"));
        assertFalse(text.contains(StockBetaNoticeRenderer.SAME_STOCK_TIP), "不同股不得提示可直接保留");
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.DISCLAIMER));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.SUBSCRIBE_HINT));
    }

    @Test
    @DisplayName("α退役切流_α无在途仓时不输出退场段且不误加同股提示")
    void renderCutover_nullRetiredAlpha_omitsRetiredLeg() {
        TornStockVirtualBatchDO newBeta = betaBatch("BB-FIRST-003", "CCC", "9.99",
                LocalDateTime.of(2027, 1, 10, 8, 0));

        String text = StockBetaNoticeRenderer.renderCutover(null, newBeta, CUTOVER_BAR, false);

        assertTrue(text.startsWith("【策略升级｜α正式退役 → β正式启航】\n"));
        assertTrue(text.contains(StockBetaNoticeRenderer.CUTOVER_DECLARATION));
        assertFalse(text.contains("原α仓退场"), "无原α仓时不得输出退场段");
        assertFalse(text.contains("α退场价格"));
        assertFalse(text.contains(StockBetaNoticeRenderer.SAME_STOCK_TIP));
        assertTrue(text.contains("β首单建仓：CCC（新批次 BB-FIRST-003）"));
        assertTrue(text.contains("买入参考价：$9.99"));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.DISCLAIMER));
        assertEquals(1, occurrences(text, StockBetaNoticeRenderer.SUBSCRIBE_HINT));
    }

    @Test
    @DisplayName("批次为空_渲染抛出空指针且不产出缺身份通知")
    void renderEntry_nullBatch_throwsNullPointerException() {
        assertThrows(NullPointerException.class, () -> StockBetaNoticeRenderer.renderEntry(null, ENTRY_BAR));
    }

    @Test
    @DisplayName("β换仓原仓批次为空_渲染抛出空指针")
    void renderRebalance_nullClosedBatch_throwsNullPointerException() {
        TornStockVirtualBatchDO replacement = betaBatch("BB-NEW-005", "NEW", "1.00",
                LocalDateTime.of(2027, 1, 5, 8, 0));
        assertThrows(NullPointerException.class,
                () -> StockBetaNoticeRenderer.renderRebalance(null, replacement, REBALANCE_BAR));
    }

    private TornStockVirtualBatchDO betaBatch(String batchNo, String shortname, String entryPrice,
                                             LocalDateTime followUntil) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setBatchNo(batchNo);
        batch.setStocksShortname(shortname);
        batch.setEntryReferencePrice(new BigDecimal(entryPrice));
        batch.setFollowUntil(followUntil);
        return batch;
    }

    private int occurrences(String text, String token) {
        int count = 0;
        int fromIndex = 0;
        int hit = text.indexOf(token, fromIndex);
        while (hit >= 0) {
            count++;
            fromIndex = hit + token.length();
            hit = text.indexOf(token, fromIndex);
        }
        return count;
    }
}
